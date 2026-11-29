package app.quietkey;

import java.io.DataInputStream;
import java.io.EOFException;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.security.cert.CertificateException;
import java.security.cert.X509Certificate;
import java.util.Arrays;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;

/**
 * 2.0.1: the relay server saved in Device settings, from the setup QR the relay prints
 * ({@code enigma-relay:1?host=…&port=…&pin=…&code=…}). One relay serves every group on this phone.
 *
 * Only a connection check is implemented: a pinned TLS 1.3 connection that accepts exactly the
 * relay key in the link (never a certificate authority) and reads the relay's ERL1 greeting.
 * Nothing is sent and the one-time setup code is not used. Messages do not travel through the
 * relay yet (planned stage R2). Pure Java, no Android dependency.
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

    /** Connection check: pinned TLS 1.3, then the relay's ERL1 greeting. Sends nothing. Blocks up to about {@code timeoutMs} per step. */
    public void probe(int timeoutMs)throws IOException{
        SSLContext tls;
        try{tls=SSLContext.getInstance("TLSv1.3");tls.init(null,new TrustManager[]{pinned(pin)},new SecureRandom());}
        catch(Exception e){throw new IOException("This phone's Android can't make TLS 1.3 connections (Android 10 or later is needed)");}
        try(SSLSocket s=(SSLSocket)tls.getSocketFactory().createSocket()){
            s.setEnabledProtocols(new String[]{"TLSv1.3"});
            try{s.connect(new InetSocketAddress(host,port),timeoutMs);}
            catch(IOException e){throw new IOException("Couldn't reach "+address()+". Check the phone is on the same network as the relay, the relay is running, and the computer's firewall allows it.");}
            s.setSoTimeout(timeoutMs);
            try{s.startHandshake();}
            catch(IOException e){if(hasCause(e,CertificateException.class))throw new IOException("Something answered at "+address()+", but its key doesn't match the setup QR. Don't use it.");throw new IOException("The secure connection to "+address()+" failed: "+e.getMessage());}
            DataInputStream in=new DataInputStream(s.getInputStream());
            try{
                int type=in.read();int n=in.readInt();if(type!=0x01||n!=4+32)throw new IOException("That server is not an Enigma relay");
                byte[] body=new byte[n];in.readFully(body);
                if(!"ERL1".equals(new String(body,0,4,StandardCharsets.US_ASCII)))throw new IOException("That relay speaks a different version");
            }catch(EOFException e){throw new IOException("That server is not an Enigma relay");}
        }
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
    private static byte[] sha256(byte[] b){try{return MessageDigest.getInstance("SHA-256").digest(b);}catch(Exception e){throw new IllegalStateException(e);}}
    private static String b64(byte[] b){return Base64.getUrlEncoder().withoutPadding().encodeToString(b);}
    private static byte[] un64(String s,int n,String error){
        if(s==null)throw new IllegalArgumentException(error);byte[] b;try{b=Base64.getUrlDecoder().decode(s);}catch(IllegalArgumentException e){throw new IllegalArgumentException(error);}
        if(b.length!=n){Arrays.fill(b,(byte)0);throw new IllegalArgumentException(error);}return b;
    }
}
