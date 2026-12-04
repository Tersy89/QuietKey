package app.quietkey;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.Closeable;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.security.cert.CertificateException;
import java.security.cert.X509Certificate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;

/**
 * The relay server saved in Device settings, from the join QR the relay prints
 * ({@code enigma-relay:1?host=…&port=…&pin=…&code=…}). One relay serves every group on this phone.
 *
 * 2.1.0 (stage R2): the phone's side of ERL2. Every connection is TLS 1.3 to exactly the relay key in
 * the link (never a certificate authority), then shows the access code. A send connection shows
 * nothing else, so the relay can't tell who is sending. A mailbox connection proves this phone's
 * identity key with an Ed25519 signature over the relay's challenge and pin (domain-separated from
 * every other Enigma signature) and can then list, fetch and delete only its own mailbox. Packages
 * are padded before they leave the phone so their size says little. The relay only ever carries
 * ENG6 packages, which are already end-to-end encrypted. Pure Java, no Android dependency.
 */
public final class RelayLink {
    public static final String PREFIX="enigma-relay:1?";
    public static final int PIN=32,CODE=16;
    public final String host;public final int port;private final byte[] pin,code;

    public RelayLink(String host,int port,byte[] pin,byte[] code){
        if(!validHost(host))throw new IllegalArgumentException("The relay address is not valid");
        if(port<1||port>65535)throw new IllegalArgumentException("The relay port is not valid");
        if(pin==null||pin.length!=PIN)throw new IllegalArgumentException("The relay key pin is missing or damaged");
        if(code!=null&&code.length!=CODE)throw new IllegalArgumentException("The setup code is damaged");
        this.host=host;this.port=port;this.pin=pin.clone();this.code=code==null?null:code.clone();
    }
    public byte[] pin(){return pin.clone();}
    public byte[] code(){return code==null?null:code.clone();}
    public boolean hasCode(){return code!=null;}
    /** The pin in short groups, for comparing with what the relay printed. */
    public String pinText(){return b64(pin);}
    public String address(){return (host.indexOf(':')>=0?"["+host+"]":host)+":"+port;}
    public RelayLink withHost(String newHost){return new RelayLink(newHost,port,pin,code);}

    /** Parses a setup link strictly. A blank host (the relay didn't know its own address) is returned as "" via {@link #parseAllowingBlankHost}. */
    public static RelayLink parse(String text){
        RelayLink l=parseAllowingBlankHost(text,null);if(l==null)throw new IllegalArgumentException("This setup link has no address. Type the relay's address.");return l;
    }
    /** As {@link #parse}, but a blank host is replaced by {@code fallbackHost}; returns null if both are blank. */
    public static RelayLink parseAllowingBlankHost(String text,String fallbackHost){
        if(text==null)throw new IllegalArgumentException("Scan or paste the relay's setup link");
        String s=text.trim();if(s.length()>600||!s.startsWith(PREFIX))throw new IllegalArgumentException("That is not an Enigma relay setup link");
        Map<String,String> q=new LinkedHashMap<>();
        for(String part:s.substring(PREFIX.length()).split("&",-1)){
            int eq=part.indexOf('=');if(eq<=0)throw new IllegalArgumentException("The setup link is damaged");
            String k=part.substring(0,eq),v;try{v=URLDecoder.decode(part.substring(eq+1),"UTF-8");}catch(Exception e){throw new IllegalArgumentException("The setup link is damaged");}
            if(q.put(k,v)!=null)throw new IllegalArgumentException("The setup link is damaged");
        }
        String host=q.getOrDefault("host","").trim();if(host.isEmpty())host=fallbackHost==null?"":fallbackHost.trim();if(host.isEmpty())return null;
        int port;try{port=Integer.parseInt(q.getOrDefault("port",""));}catch(NumberFormatException e){throw new IllegalArgumentException("The relay port is not valid");}
        byte[] pin=un64(q.get("pin"),PIN,"The relay key pin is missing or damaged");
        String c=q.get("code");byte[] code=c==null||c.isEmpty()?null:un64(c,CODE,"The setup code is damaged");
        return new RelayLink(host,port,pin,code);
    }
    public String toLink(){return PREFIX+"host="+host+"&port="+port+"&pin="+b64(pin)+(code==null?"":"&code="+b64(code));}

    static boolean validHost(String h){
        if(h==null||h.isEmpty()||h.length()>253)return false;
        if(h.indexOf(':')>=0)return h.matches("[0-9A-Fa-f:.]{2,45}");
        return h.matches("[A-Za-z0-9]([A-Za-z0-9-]{0,62}[A-Za-z0-9])?(\\.[A-Za-z0-9]([A-Za-z0-9-]{0,62}[A-Za-z0-9])?)*");
    }

    // ---------------------------------------------------------------- ERL2
    static final String VERSION="ERL2";
    static final int CHALLENGE=0x01,HELLO=0x02,WELCOME=0x04,PUT=0x10,ACCEPTED=0x11,WAIT=0x20,ITEMS=0x21,GET=0x22,ITEM=0x23,DONE=0x24,OK=0x25,ERROR=0x7F;
    static final int MODE_SEND=0,MODE_MAILBOX=1,ID=16,NONCE=32,MAX_WAIT=30,MAX_LISTED=10000;
    public static final int MAX_PACKAGE=64*1024*1024;
    static final int E_DENIED=2,E_NOT_FOUND=4,E_QUOTA=5,E_TOO_LARGE=6,E_BAD_SIGNATURE=8,E_FULL=9;

    /** A refusal from the relay, in plain words. */
    public static final class Refused extends IOException {
        public final int code;
        Refused(int code,String relayMessage){super(explain(code,relayMessage));this.code=code;}
        private static String explain(int code,String m){
            switch(code){
                case E_DENIED:return "The relay refused this phone's access code. Scan the relay's current join QR again.";
                case E_QUOTA:return "A recipient's mailbox on the relay is full. It empties as they collect their messages.";
                case E_FULL:return "The relay is full. Try again later, or ask whoever runs it to give it more memory.";
                case E_TOO_LARGE:return "That is too large for the relay.";
                case E_NOT_FOUND:return "That message is no longer on the relay.";
                default:return "The relay refused: "+m;
            }
        }
    }
    /** Something waiting in this phone's mailbox. */
    public static final class Item{public final byte[] id;public final int size;Item(byte[] id,int size){this.id=id;this.size=size;}}

    /** Where a member's messages wait on this relay: a hash of this relay's pin and their Ed25519 identity key. */
    public byte[] mailboxOf(byte[] identitySignKey){return mailboxOf(pin,identitySignKey);}
    static byte[] mailboxOf(byte[] pin,byte[] identitySignKey){return Arrays.copyOf(sha256(label("Enigma/relay/mailbox/v2"),pin,identitySignKey),ID);}
    static byte[] mailboxAuth(byte[] nonce,byte[] pin,byte[] identitySignKey){return concat(label("Enigma/relay/mailbox-auth/v2"),nonce,pin,identitySignKey);}

    /**
     * Connection check: pinned TLS 1.3, the relay's ERL2 greeting, and the access code (a send
     * connection that sends nothing else). Blocks up to about {@code timeoutMs} per step.
     */
    public void probe(int timeoutMs)throws IOException{try(Session s=send(timeoutMs)){s.checkOpen();}}
    /** A send-only connection: the relay learns this phone's IP address but not who is sending. */
    public Session send(int timeoutMs)throws IOException{return open(timeoutMs,null);}
    /** Opens this phone's own mailbox. */
    public Session mailbox(Identity me,int timeoutMs)throws IOException{if(me==null)throw new IOException("Unlock Enigma first");return open(timeoutMs,me);}

    private Session open(int timeoutMs,Identity me)throws IOException{
        if(code==null)throw new IOException("This relay link has no access code. Scan the relay's join QR again.");
        SSLContext tls;
        try{tls=SSLContext.getInstance("TLSv1.3");tls.init(null,new TrustManager[]{pinned(pin)},new SecureRandom());}
        catch(Exception e){throw new IOException("This phone's Android can't make TLS 1.3 connections (Android 10 or later is needed)");}
        SSLSocket s=(SSLSocket)tls.getSocketFactory().createSocket();
        try{
            s.setEnabledProtocols(new String[]{"TLSv1.3"});
            try{s.connect(new InetSocketAddress(host,port),timeoutMs);}
            catch(IOException e){throw new IOException("Couldn't reach "+address()+". Check the phone is on the same network as the relay, the relay is running, and the computer's firewall allows it.");}
            s.setSoTimeout(timeoutMs);
            try{s.startHandshake();}
            catch(IOException e){if(hasCause(e,CertificateException.class))throw new IOException("Something answered at "+address()+", but its key doesn't match the relay's QR. Don't use it.");throw new IOException("The secure connection to "+address()+" failed: "+e.getMessage());}
            DataInputStream in=new DataInputStream(new BufferedInputStream(s.getInputStream()));
            DataOutputStream out=new DataOutputStream(new BufferedOutputStream(s.getOutputStream()));
            byte[] nonce;
            try{
                int type=in.read();int n=in.readInt();if(type!=CHALLENGE||n!=4+NONCE)throw new IOException("That server is not an Enigma relay");
                byte[] body=new byte[n];in.readFully(body);
                if(!VERSION.equals(new String(body,0,4,StandardCharsets.US_ASCII)))throw new IOException("That relay runs a different version. Update the relay program and Enigma.");
                nonce=Arrays.copyOfRange(body,4,4+NONCE);
            }catch(EOFException e){throw new IOException("That server is not an Enigma relay");}
            byte[] hello=me==null?concat(code,new byte[]{MODE_SEND}):concat(code,new byte[]{MODE_MAILBOX},me.publicKey.sign,me.signClassic(mailboxAuth(nonce,pin,me.publicKey.sign)));
            frame(out,HELLO,hello);
            byte[] w=expect(in,WELCOME,1+ID);if(w.length!=1+ID||w[0]!=(me==null?MODE_SEND:MODE_MAILBOX))throw new IOException("Unexpected reply from the relay");
            return new Session(s,in,out,timeoutMs);
        }catch(IOException|RuntimeException e){try{s.close();}catch(IOException ignored){}throw e;}
    }

    /** One open connection to the relay. Not thread-safe. */
    public static final class Session implements Closeable {
        private final SSLSocket socket;private final DataInputStream in;private final DataOutputStream out;private final int timeoutMs;
        Session(SSLSocket socket,DataInputStream in,DataOutputStream out,int timeoutMs){this.socket=socket;this.in=in;this.out=out;this.timeoutMs=timeoutMs;}
        void checkOpen()throws IOException{if(socket.isClosed())throw new IOException("The relay closed the connection");}
        /** Leaves an already padded package for these mailboxes. A retry of the same package is accepted once. */
        public void put(byte[] id,List<byte[]> mailboxes,byte[] padded)throws IOException{
            if(id.length!=ID||mailboxes.isEmpty()||mailboxes.size()>64||padded.length>MAX_PACKAGE)throw new IOException("Too many recipients or too large for the relay");
            byte[] head=new byte[ID+2+mailboxes.size()*ID];System.arraycopy(id,0,head,0,ID);head[ID]=(byte)(mailboxes.size()>>>8);head[ID+1]=(byte)mailboxes.size();
            for(int i=0;i<mailboxes.size();i++){byte[] m=mailboxes.get(i);if(m.length!=ID)throw new IOException("Bad mailbox");System.arraycopy(m,0,head,ID+2+i*ID,ID);}
            out.writeByte(PUT);out.writeInt(head.length+padded.length);out.write(head);out.write(padded);out.flush();
            if(!Arrays.equals(expect(in,ACCEPTED,ID),id))throw new IOException("The relay confirmed a different message");
        }
        /** Waits up to {@code seconds} for something in this mailbox, then lists what is waiting. */
        public List<Item> await(int seconds)throws IOException{
            int wait=Math.max(0,Math.min(MAX_WAIT,seconds));socket.setSoTimeout(timeoutMs+wait*1000);
            try{
                frame(out,WAIT,new byte[]{(byte)(wait>>>8),(byte)wait});
                byte[] b=expect(in,ITEMS,4+20*MAX_LISTED);if(b.length<4)throw new IOException("Bad list from the relay");
                int n=((b[0]&0xff)<<24)|((b[1]&0xff)<<16)|((b[2]&0xff)<<8)|(b[3]&0xff);
                if(n<0||n>MAX_LISTED||b.length!=4+20*n)throw new IOException("Bad list from the relay");
                List<Item> l=new ArrayList<>(n);
                for(int i=0;i<n;i++){int at=4+20*i;int size=((b[at+16]&0xff)<<24)|((b[at+17]&0xff)<<16)|((b[at+18]&0xff)<<8)|(b[at+19]&0xff);l.add(new Item(Arrays.copyOfRange(b,at,at+16),size));}
                return l;
            }finally{socket.setSoTimeout(timeoutMs);}
        }
        public byte[] get(byte[] id)throws IOException{
            frame(out,GET,id);byte[] b=expect(in,ITEM,ID+MAX_PACKAGE);
            if(b.length<ID||!Arrays.equals(Arrays.copyOf(b,ID),id))throw new IOException("The relay returned a different message");
            return Arrays.copyOfRange(b,ID,b.length);
        }
        /** Collected: the relay deletes it for this phone. */
        public void done(byte[] id)throws IOException{frame(out,DONE,id);expect(in,OK,ID);}
        @Override public void close()throws IOException{socket.close();}
    }
    private static void frame(DataOutputStream out,int type,byte[] body)throws IOException{out.writeByte(type);out.writeInt(body.length);out.write(body);out.flush();}
    private static byte[] expect(DataInputStream in,int type,int max)throws IOException{
        int t=in.read();if(t<0)throw new EOFException("The relay closed the connection");
        int n=in.readInt();if(n<0||n>Math.max(max,4096))throw new IOException("Reply from the relay is too large");
        byte[] b=new byte[n];in.readFully(b);
        if(t==ERROR){int code=n>0?b[0]&0xff:0;throw new Refused(code,new String(b,Math.min(1,n),Math.max(0,n-1),StandardCharsets.UTF_8));}
        if(t!=type)throw new IOException("Unexpected reply from the relay");
        return b;
    }

    // ---------------------------------------------------------------- padding
    /**
     * Pads a package before it leaves the phone: a 4-byte length, the package, then zeros up to the
     * next power of two (at least 1 KiB) or, above 1 MiB, the next whole MiB. The relay and the network
     * see only the padded size.
     */
    public static byte[] pad(byte[] packet){
        long need=4L+packet.length;long size;
        if(need<=1024)size=1024;else if(need<=1024*1024){size=1024;while(size<need)size*=2;}else size=((need+1024*1024-1)/(1024*1024))*(1024*1024);
        if(size>MAX_PACKAGE)throw new IllegalArgumentException("Too large for the relay");
        byte[] out=new byte[(int)size];int n=packet.length;out[0]=(byte)(n>>>24);out[1]=(byte)(n>>>16);out[2]=(byte)(n>>>8);out[3]=(byte)n;System.arraycopy(packet,0,out,4,n);return out;
    }
    public static byte[] unpad(byte[] padded)throws IOException{
        if(padded.length<4)throw new IOException("Damaged relay package");
        int n=((padded[0]&0xff)<<24)|((padded[1]&0xff)<<16)|((padded[2]&0xff)<<8)|(padded[3]&0xff);
        if(n<0||n>padded.length-4)throw new IOException("Damaged relay package");
        return Arrays.copyOfRange(padded,4,4+n);
    }

    static X509TrustManager pinned(byte[] pin){
        byte[] want=pin.clone();
        return new X509TrustManager(){
            @Override public void checkClientTrusted(X509Certificate[] chain,String auth)throws CertificateException{throw new CertificateException("Not used");}
            @Override public void checkServerTrusted(X509Certificate[] chain,String auth)throws CertificateException{
                if(chain==null||chain.length==0||!MessageDigest.isEqual(want,sha256(chain[0].getPublicKey().getEncoded())))throw new CertificateException("Relay key does not match the pin");
            }
            @Override public X509Certificate[] getAcceptedIssuers(){return new X509Certificate[0];}
        };
    }
    private static boolean hasCause(Throwable t,Class<?> c){for(int i=0;t!=null&&i<10;i++,t=t.getCause())if(c.isInstance(t))return true;return false;}
    private static byte[] sha256(byte[]... parts){try{MessageDigest d=MessageDigest.getInstance("SHA-256");for(byte[] p:parts)d.update(p);return d.digest();}catch(Exception e){throw new IllegalStateException(e);}}
    private static byte[] label(String s){return (s+"\0").getBytes(StandardCharsets.UTF_8);}
    private static byte[] concat(byte[]... parts){int n=0;for(byte[] p:parts)n+=p.length;byte[] out=new byte[n];int at=0;for(byte[] p:parts){System.arraycopy(p,0,out,at,p.length);at+=p.length;}return out;}
    private static String b64(byte[] b){return Base64.getUrlEncoder().withoutPadding().encodeToString(b);}
    private static byte[] un64(String s,int n,String error){
        if(s==null)throw new IllegalArgumentException(error);byte[] b;try{b=Base64.getUrlDecoder().decode(s);}catch(IllegalArgumentException e){throw new IllegalArgumentException(error);}
        if(b.length!=n){Arrays.fill(b,(byte)0);throw new IllegalArgumentException(error);}return b;
    }
}
