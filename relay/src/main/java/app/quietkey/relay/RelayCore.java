package app.quietkey.relay;

import static app.quietkey.relay.RelayWire.*;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.util.*;
import java.util.function.LongSupplier;

/**
 * The relay's decisions, with no sockets (ERL2, stage R2): who may connect, what may be queued, when
 * it is deleted. Anyone with the access code may drop packages into any mailbox; only the holder of
 * a mailbox's key may list, fetch and delete them. Packages are held in memory only, until every
 * addressed mailbox has collected them or the hold time ends. Only the access code is saved, so a
 * restart empties the queue.
 */
public final class RelayCore {
    public static final long DEFAULT_MAILBOX_QUOTA=256L*1024*1024,DEFAULT_TOTAL_QUOTA=1024L*1024*1024;
    public static final long MIN_HOLD=60L*60*1000,DEFAULT_HOLD=7L*24*60*60*1000,MAX_HOLD=30L*24*60*60*1000;
    public static final int MAX_ITEMS_PER_MAILBOX=5000;

    private final LongSupplier clock;private final Path stateFile;
    private final long mailboxQuota,totalQuota,holdMillis;
    private byte[] accessCode;
    private final Map<String,Item> items=new HashMap<>();
    private final Map<String,Box> boxes=new HashMap<>();
    private long totalBytes;

    private static final class Item {
        final byte[] id,blob,digest;final long expires;final Set<String> pending=new LinkedHashSet<>();
        Item(byte[] id,byte[] blob,long expires){this.id=id;this.blob=blob;this.digest=sha256(blob);this.expires=expires;}
    }
    private static final class Box {final LinkedHashSet<String> ids=new LinkedHashSet<>();long bytes;}
    /** An admitted connection: a sender (no mailbox) or the proven owner of one mailbox. */
    public static final class Session {
        public final int mode;public final byte[] mailbox;
        Session(int mode,byte[] mailbox){this.mode=mode;this.mailbox=mailbox;}
    }
    public static final class Listed {
        public final byte[] id;public final int size;
        Listed(byte[] id,int size){this.id=id;this.size=size;}
    }

    public RelayCore(Path stateFile,LongSupplier clock,long mailboxQuota,long totalQuota,long holdMillis)throws IOException{
        if(holdMillis<MIN_HOLD||holdMillis>MAX_HOLD)throw new IllegalArgumentException("Hold time must be between 1 hour and 30 days");
        this.stateFile=stateFile;this.clock=clock;this.mailboxQuota=mailboxQuota;this.totalQuota=totalQuota;this.holdMillis=holdMillis;
        if(stateFile!=null&&Files.exists(stateFile))load();
        if(accessCode==null){accessCode=random(CODE);save();}
    }
    public static RelayCore inMemory(LongSupplier clock){
        try{return new RelayCore(null,clock,DEFAULT_MAILBOX_QUOTA,DEFAULT_TOTAL_QUOTA,DEFAULT_HOLD);}catch(IOException e){throw new IllegalStateException(e);}
    }

    // ---------------------------------------------------------------- access
    public synchronized byte[] accessCode(){return accessCode.clone();}
    /** A new access code: the old join link stops working for new connections. */
    public synchronized byte[] newAccessCode()throws IOException{accessCode=random(CODE);save();return accessCode.clone();}
    private void checkCode(byte[] code){if(code==null||!MessageDigest.isEqual(code,accessCode))throw new RelayException(E_DENIED,"Wrong access code");}
    public synchronized Session admitSender(byte[] code){checkCode(code);return new Session(MODE_SEND,null);}
    public synchronized Session admitMailbox(byte[] code,byte[] identityKey,byte[] nonce,byte[] pin,byte[] signature){
        checkCode(code);
        if(!verify(identityKey,mailboxAuth(nonce,pin,identityKey),signature))throw new RelayException(E_BAD_SIGNATURE,"Signature is not valid");
        return new Session(MODE_MAILBOX,mailbox(pin,identityKey));
    }

    // ---------------------------------------------------------------- queue
    public synchronized void put(Session s,byte[] id,List<byte[]> mailboxes,byte[] blob){
        expire();
        if(id==null||id.length!=ID||mailboxes.isEmpty()||mailboxes.size()>MAX_RECIPIENTS||blob.length==0)throw new RelayException(E_BAD_REQUEST,"Bad package");
        if(blob.length>MAX_PACKAGE)throw new RelayException(E_TOO_LARGE,"Package too large");
        Set<String> to=new LinkedHashSet<>();
        for(byte[] m:mailboxes){if(m.length!=ID||!to.add(b64(m)))throw new RelayException(E_BAD_REQUEST,"Bad recipient list");}
        Item old=items.get(b64(id));
        if(old!=null){
            if(!MessageDigest.isEqual(old.digest,sha256(blob)))throw new RelayException(E_BAD_REQUEST,"Different package with the same ID");
            return; // A retry of something still queued: already accepted.
        }
        for(String b:to){Box box=boxes.get(b);if(box!=null&&(box.bytes+blob.length>mailboxQuota||box.ids.size()>=MAX_ITEMS_PER_MAILBOX))throw new RelayException(E_QUOTA,"A recipient's mailbox is full");}
        if(totalBytes+blob.length>totalQuota)throw new RelayException(E_FULL,"The relay is full");
        Item item=new Item(id.clone(),blob,clock.getAsLong()+holdMillis);item.pending.addAll(to);
        items.put(b64(id),item);totalBytes+=blob.length;
        for(String b:to){Box box=boxes.computeIfAbsent(b,k->new Box());box.ids.add(b64(id));box.bytes+=blob.length;}
        notifyAll();
    }
    private Session mine(Session s){if(s.mode!=MODE_MAILBOX)throw new RelayException(E_DENIED,"Open your mailbox first");return s;}
    public synchronized List<Listed> list(Session s){
        mine(s);expire();List<Listed> l=new ArrayList<>();Box box=boxes.get(b64(s.mailbox));
        if(box!=null)for(String id:box.ids){Item i=items.get(id);if(i!=null&&l.size()<MAX_LISTED)l.add(new Listed(i.id,i.blob.length));}
        return l;
    }
    /** Lists this mailbox, waiting up to {@code maxWaitMillis} for something to arrive (long poll). */
    public synchronized List<Listed> await(Session s,long maxWaitMillis)throws InterruptedException{
        long until=System.currentTimeMillis()+Math.max(0,maxWaitMillis);
        while(true){
            List<Listed> l=list(s);long left=until-System.currentTimeMillis();
            if(!l.isEmpty()||left<=0)return l;
            wait(left);
        }
    }
    public synchronized byte[] get(Session s,byte[] id){
        mine(s);expire();Item i=items.get(b64(id));
        if(i==null||!i.pending.contains(b64(s.mailbox)))throw new RelayException(E_NOT_FOUND,"Nothing with that ID for you");
        return i.blob;
    }
    /** Collected: forget it for this mailbox, and delete the package once nobody else needs it. */
    public synchronized void done(Session s,byte[] id){
        mine(s);Item i=items.get(b64(id));String me=b64(s.mailbox);
        if(i==null||!i.pending.contains(me))throw new RelayException(E_NOT_FOUND,"Nothing with that ID for you");
        drop(i,me);
    }
    private void drop(Item i,String box){
        if(!i.pending.remove(box))return;
        Box b=boxes.get(box);if(b!=null){b.ids.remove(b64(i.id));b.bytes-=i.blob.length;if(b.ids.isEmpty())boxes.remove(box);}
        if(i.pending.isEmpty()){items.remove(b64(i.id));totalBytes-=i.blob.length;}
    }
    private void expire(){
        long now=clock.getAsLong();
        for(Item i:new ArrayList<>(items.values()))if(now>=i.expires)for(String b:new ArrayList<>(i.pending))drop(i,b);
    }
    /** Drops expired packages; the server calls this once a minute. */
    public synchronized void sweep(){expire();}
    public synchronized long totalBytes(){return totalBytes;}
    public synchronized int itemCount(){return items.size();}
    public synchronized int mailboxCount(){return boxes.size();}

    // ---------------------------------------------------------------- saved configuration
    private void load()throws IOException{
        Properties p=new Properties();try(InputStream in=Files.newInputStream(stateFile)){p.load(in);}
        String a=p.getProperty("access");
        if(a!=null)accessCode=un64(a);
        else for(String k:new TreeSet<>(p.stringPropertyNames()))if(k.startsWith("setup.")){accessCode=un64(k.substring(6));break;} // R1 setup code: the printed link keeps working
        if(accessCode!=null&&accessCode.length!=CODE)throw new IOException("Damaged relay state: access code");
        if(accessCode!=null&&a==null)save();
    }
    private void save()throws IOException{
        if(stateFile==null)return;
        Properties p=new Properties();p.setProperty("access",b64(accessCode));
        Path tmp=stateFile.resolveSibling(stateFile.getFileName()+".tmp");
        try(OutputStream out=Files.newOutputStream(tmp)){p.store(out,"Enigma relay configuration: the access code. No messages are stored here.");}
        Files.move(tmp,stateFile,StandardCopyOption.REPLACE_EXISTING,StandardCopyOption.ATOMIC_MOVE);
    }
}
