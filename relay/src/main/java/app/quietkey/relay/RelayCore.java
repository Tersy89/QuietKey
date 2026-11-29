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
 * The relay's decisions, with no sockets: who may connect, what may be queued, when it is
 * deleted. Packages are held in memory only, until every addressed mailbox has collected them or
 * the owner's hold time ends. Only configuration (setup codes, the owner's relay admin key and
 * the signed access list) is saved, so a restart empties the queue and senders re-send.
 */
public final class RelayCore {
    public static final long DEFAULT_MAILBOX_QUOTA=256L*1024*1024,DEFAULT_TOTAL_QUOTA=1024L*1024*1024;
    public static final int MAX_LIMITED_ITEMS=20,MAX_SETUP_CODES=8;

    private final LongSupplier clock;private final Path stateFile;
    private final long mailboxQuota,totalQuota;
    private final Set<String> setupCodes=new LinkedHashSet<>();
    private final Map<String,Group> groups=new HashMap<>();
    private long totalBytes;

    private static final class Group {
        final byte[] handle,admin;AccessList access;
        final Map<String,Item> items=new LinkedHashMap<>();final Map<String,Long> usage=new HashMap<>();
        Group(byte[] handle,byte[] admin){this.handle=handle;this.admin=admin;}
    }
    private static final class Item {
        final byte[] id,blob,digest;final long expires;final boolean limited;final Set<String> pending=new LinkedHashSet<>();
        Item(byte[] id,byte[] blob,long expires,boolean limited){this.id=id;this.blob=blob;this.digest=sha256(blob);this.expires=expires;this.limited=limited;}
    }
    /** An authenticated connection. Its role is re-checked on every request, so removal takes effect at once. */
    public static class Session {
        public final byte[] group,publicKey,mailbox;
        Session(byte[] group,byte[] publicKey){this.group=group;this.publicKey=publicKey;this.mailbox=RelayWire.mailbox(publicKey);}
    }
    public static final class Listed {
        public final byte[] id;public final int size;
        Listed(byte[] id,int size){this.id=id;this.size=size;}
    }

    public RelayCore(Path stateFile,LongSupplier clock,long mailboxQuota,long totalQuota)throws IOException{
        this.stateFile=stateFile;this.clock=clock;this.mailboxQuota=mailboxQuota;this.totalQuota=totalQuota;
        if(stateFile!=null&&Files.exists(stateFile))load();
    }
    public static RelayCore inMemory(LongSupplier clock){
        try{return new RelayCore(null,clock,DEFAULT_MAILBOX_QUOTA,DEFAULT_TOTAL_QUOTA);}catch(IOException e){throw new IllegalStateException(e);}
    }

    // ---------------------------------------------------------------- setup and admission
    /** A new one-time setup code for the QR. Each code can claim one group. */
    public synchronized byte[] newSetupCode()throws IOException{
        if(setupCodes.size()>=MAX_SETUP_CODES)throw new RelayException(E_FULL,"Too many unused setup codes");
        byte[] c=random(CODE);setupCodes.add(b64(c));save();return c;
    }
    public synchronized List<byte[]> setupCodes(){List<byte[]> l=new ArrayList<>();for(String s:setupCodes)l.add(un64(s));return l;}
    public synchronized int groupCount(){return groups.size();}

    public synchronized Session claim(byte[] group,byte[] adminPublic,byte[] code,byte[] nonce,byte[] pin,byte[] signature)throws IOException{
        String found=null;
        for(String s:setupCodes)if(MessageDigest.isEqual(un64(s),code))found=s;
        if(found==null)throw new RelayException(E_DENIED,"Unknown or used setup code");
        if(!verify(adminPublic,claimMessage(nonce,pin,group,adminPublic,code),signature))throw new RelayException(E_BAD_SIGNATURE,"Claim signature is not valid");
        if(groups.containsKey(b64(group)))throw new RelayException(E_DENIED,"This group already uses this relay");
        setupCodes.remove(found);groups.put(b64(group),new Group(group.clone(),adminPublic.clone()));save();
        return new Session(group.clone(),adminPublic.clone());
    }

    public synchronized Session authenticate(byte[] group,byte[] relayPublic,byte[] token,byte[] nonce,byte[] pin,byte[] signature){
        if(!verify(relayPublic,authMessage(nonce,pin,group,relayPublic),signature))throw new RelayException(E_BAD_SIGNATURE,"Signature is not valid");
        Group g=groups.get(b64(group));if(g==null)throw new RelayException(E_UNKNOWN_GROUP,"This relay does not serve that group");
        Session s=new Session(group.clone(),relayPublic.clone());
        int role=role(g,s,token);if(role<0)throw new RelayException(E_DENIED,"Not allowed on this relay");
        return role==ROLE_LIMITED?new TokenSession(s.group,s.publicKey,token.clone()):s;
    }
    /** A phone that showed the group token but is not yet in the access list; it keeps the token to re-check it. */
    private static final class TokenSession extends Session {
        final byte[] token;TokenSession(byte[] g,byte[] p,byte[] t){super(g,p);this.token=t;}
    }

    private static int role(Group g,Session s,byte[] token){
        if(Arrays.equals(s.publicKey,g.admin))return ROLE_ADMIN;
        if(g.access!=null&&g.access.contains(s.publicKey))return ROLE_MEMBER;
        if(g.access!=null&&g.access.tokenMatches(token))return ROLE_LIMITED;
        return -1;
    }
    public synchronized int role(Session s){
        Group g=groups.get(b64(s.group));if(g==null)return -1;
        return role(g,s,s instanceof TokenSession?((TokenSession)s).token:null);
    }
    private Group require(Session s,int minRole){
        Group g=groups.get(b64(s.group));if(g==null)throw new RelayException(E_UNKNOWN_GROUP,"This relay does not serve that group");
        int r=role(g,s,s instanceof TokenSession?((TokenSession)s).token:null);
        if(r<minRole)throw new RelayException(E_DENIED,"Not allowed on this relay");
        return g;
    }
    private static boolean allowed(Group g,byte[] mailbox){
        if(Arrays.equals(mailbox,RelayWire.mailbox(g.admin)))return true;
        if(g.access!=null)for(byte[] m:g.access.members)if(Arrays.equals(RelayWire.mailbox(m),mailbox))return true;
        return false;
    }

    // ---------------------------------------------------------------- queue
    public synchronized void put(Session s,byte[] id,List<byte[]> mailboxes,byte[] blob){
        Group g=require(s,ROLE_LIMITED);expire(g);
        boolean limited=role(s)==ROLE_LIMITED;
        if(id.length!=ID||mailboxes.isEmpty()||mailboxes.size()>MAX_RECIPIENTS||blob.length==0)throw new RelayException(E_BAD_REQUEST,"Bad package");
        if(blob.length>(limited?MAX_LIMITED_PACKAGE:MAX_PACKAGE))throw new RelayException(E_TOO_LARGE,"Package too large");
        Set<String> boxes=new LinkedHashSet<>();
        for(byte[] m:mailboxes){if(m.length!=ID||!boxes.add(b64(m)))throw new RelayException(E_BAD_REQUEST,"Bad recipient list");}
        if(limited){
            if(boxes.size()!=1||!boxes.contains(b64(RelayWire.mailbox(g.admin))))throw new RelayException(E_DENIED,"Until registered, a phone may only write to the owner");
            int n=0;for(Item i:g.items.values())if(i.limited)n++;
            if(n>=MAX_LIMITED_ITEMS)throw new RelayException(E_FULL,"Too many registrations waiting");
        }
        for(String b:boxes)if(!allowed(g,un64(b)))throw new RelayException(E_DENIED,"A recipient is not registered on this relay");
        Item old=g.items.get(b64(id));
        if(old!=null){
            if(!MessageDigest.isEqual(old.digest,sha256(blob)))throw new RelayException(E_BAD_REQUEST,"Different package with the same ID");
            return; // A retry of something still queued: already accepted.
        }
        for(String b:boxes)if(g.usage.getOrDefault(b,0L)+blob.length>mailboxQuota)throw new RelayException(E_QUOTA,"A recipient's mailbox is full");
        if(totalBytes+blob.length>totalQuota)throw new RelayException(E_FULL,"The relay is full");
        long hold=g.access==null?DEFAULT_HOLD:g.access.holdMillis;
        Item item=new Item(id.clone(),blob,clock.getAsLong()+hold,limited);item.pending.addAll(boxes);
        g.items.put(b64(id),item);totalBytes+=blob.length;
        for(String b:boxes)g.usage.merge(b,(long)blob.length,Long::sum);
    }
    public synchronized List<Listed> list(Session s){
        Group g=require(s,ROLE_MEMBER);expire(g);String me=b64(s.mailbox);List<Listed> l=new ArrayList<>();
        for(Item i:g.items.values())if(i.pending.contains(me))l.add(new Listed(i.id,i.blob.length));
        return l;
    }
    public synchronized byte[] get(Session s,byte[] id){
        Group g=require(s,ROLE_MEMBER);expire(g);Item i=g.items.get(b64(id));
        if(i==null||!i.pending.contains(b64(s.mailbox)))throw new RelayException(E_NOT_FOUND,"Nothing with that ID for you");
        return i.blob;
    }
    /** Collected: forget it for this mailbox, and delete the package once nobody else needs it. */
    public synchronized void done(Session s,byte[] id){
        Group g=require(s,ROLE_MEMBER);Item i=g.items.get(b64(id));String me=b64(s.mailbox);
        if(i==null||!i.pending.contains(me))throw new RelayException(E_NOT_FOUND,"Nothing with that ID for you");
        drop(g,i,me);
    }
    private void drop(Group g,Item i,String box){
        if(!i.pending.remove(box))return;
        g.usage.computeIfPresent(box,(k,v)->v-i.blob.length<=0?null:v-i.blob.length);
        if(i.pending.isEmpty()){g.items.remove(b64(i.id));totalBytes-=i.blob.length;}
    }
    private void expire(Group g){
        long now=clock.getAsLong();
        for(Item i:new ArrayList<>(g.items.values()))if(now>=i.expires)for(String b:new ArrayList<>(i.pending))drop(g,i,b);
    }
    /** Drops expired packages in every group; the server calls this once a minute. */
    public synchronized void sweep(){for(Group g:groups.values())expire(g);}
    public synchronized long totalBytes(){return totalBytes;}
    public synchronized int itemCount(){int n=0;for(Group g:groups.values())n+=g.items.size();return n;}

    // ---------------------------------------------------------------- access list
    public synchronized void access(Session s,byte[] wire)throws IOException{
        Group g=require(s,ROLE_ADMIN);AccessList a=AccessList.parse(wire);
        if(!Arrays.equals(a.group,g.handle))throw new RelayException(E_BAD_REQUEST,"Access list is for another group");
        if(!a.verify(g.admin))throw new RelayException(E_BAD_SIGNATURE,"Access list is not signed by the owner");
        if(g.access!=null&&a.revision<=g.access.revision)throw new RelayException(E_STALE,"Older or repeated access list");
        g.access=a;save();
        // Removed members: discard everything still waiting for their mailboxes.
        for(Item i:new ArrayList<>(g.items.values()))for(String b:new ArrayList<>(i.pending))if(!allowed(g,un64(b)))drop(g,i,b);
    }

    // ---------------------------------------------------------------- saved configuration
    private void load()throws IOException{
        Properties p=new Properties();try(InputStream in=Files.newInputStream(stateFile)){p.load(in);}
        for(String k:p.stringPropertyNames()){
            if(k.startsWith("setup."))setupCodes.add(k.substring(6));
            else if(k.startsWith("group.")&&k.endsWith(".admin")){String h=k.substring(6,k.length()-6);groups.put(h,new Group(un64(h),un64(p.getProperty(k))));}
        }
        for(Group g:groups.values()){String a=p.getProperty("group."+b64(g.handle)+".access");if(a!=null)g.access=AccessList.parse(un64(a));}
    }
    private void save()throws IOException{
        if(stateFile==null)return;
        Properties p=new Properties();
        for(String c:setupCodes)p.setProperty("setup."+c,"unused");
        for(Group g:groups.values()){
            p.setProperty("group."+b64(g.handle)+".admin",b64(g.admin));
            if(g.access!=null)p.setProperty("group."+b64(g.handle)+".access",b64(g.access.encode()));
        }
        Path tmp=stateFile.resolveSibling(stateFile.getFileName()+".tmp");
        try(OutputStream out=Files.newOutputStream(tmp)){p.store(out,"Enigma relay configuration. No messages are stored here.");}
        Files.move(tmp,stateFile,StandardCopyOption.REPLACE_EXISTING,StandardCopyOption.ATOMIC_MOVE);
    }
}
