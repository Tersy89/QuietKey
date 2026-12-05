package app.quietkey.relay;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.math.BigInteger;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPairGenerator;
import java.security.KeyStore;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.security.cert.CertificateException;
import java.security.cert.X509Certificate;
import java.security.spec.ECGenParameterSpec;
import java.util.Date;
import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;
import org.bouncycastle.asn1.x500.X500Name;
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter;
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder;
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder;

/**
 * The relay's long-term TLS key and the pinning both ends use. The relay makes its own P-256 key
 * and self-signed certificate on first start; phones accept exactly the key whose SHA-256 pin is
 * in the owner-signed relay list, never a certificate authority.
 */
public final class RelayTls {
    private RelayTls(){}
    public static final String PROTOCOL="TLSv1.3";
    private static final char[] STORE_PASSWORD="enigma-relay".toCharArray(); // Protected by the owner-only state folder, not this password.
    private static final String ALIAS="relay";

    /** Loads the relay's TLS key from the state folder, creating it on first start. */
    public static KeyStore loadOrCreate(Path file)throws Exception{
        KeyStore ks=KeyStore.getInstance("PKCS12");
        if(Files.exists(file)){try(InputStream in=Files.newInputStream(file)){ks.load(in,STORE_PASSWORD);}return ks;}
        ks=create();
        Path tmp=file.resolveSibling(file.getFileName()+".tmp");
        try(OutputStream out=Files.newOutputStream(tmp)){ks.store(out,STORE_PASSWORD);}
        Files.move(tmp,file);
        return ks;
    }
    public static KeyStore create()throws Exception{
        KeyPairGenerator g=KeyPairGenerator.getInstance("EC");g.initialize(new ECGenParameterSpec("secp256r1"),new SecureRandom());
        java.security.KeyPair kp=g.generateKeyPair();
        X500Name name=new X500Name("CN=Enigma relay");long now=System.currentTimeMillis();
        X509Certificate cert=new JcaX509CertificateConverter().getCertificate(new JcaX509v3CertificateBuilder(name,new BigInteger(64,new SecureRandom()),
                new Date(now-24L*60*60*1000),new Date(now+100L*365*24*60*60*1000),name,kp.getPublic())
                .build(new JcaContentSignerBuilder("SHA256withECDSA").build(kp.getPrivate())));
        KeyStore ks=KeyStore.getInstance("PKCS12");ks.load(null,null);
        ks.setKeyEntry(ALIAS,kp.getPrivate(),STORE_PASSWORD,new java.security.cert.Certificate[]{cert});
        return ks;
    }
    /** SHA-256 of the certificate's SubjectPublicKeyInfo: what the setup QR and relay list carry. */
    public static byte[] pin(X509Certificate cert){return RelayWire.sha256(cert.getPublicKey().getEncoded());}
    public static byte[] pin(KeyStore ks)throws Exception{return pin((X509Certificate)ks.getCertificate(ALIAS));}

    public static SSLContext server(KeyStore ks)throws Exception{
        KeyManagerFactory kmf=KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());kmf.init(ks,STORE_PASSWORD);
        SSLContext c=SSLContext.getInstance(PROTOCOL);c.init(kmf.getKeyManagers(),null,new SecureRandom());return c;
    }
    /** A client context that accepts only the relay whose key matches the pin. */
    public static SSLContext pinnedClient(byte[] pin)throws Exception{
        byte[] want=pin.clone();
        TrustManager tm=new X509TrustManager(){
            @Override public void checkClientTrusted(X509Certificate[] chain,String auth)throws CertificateException{throw new CertificateException("Not used");}
            @Override public void checkServerTrusted(X509Certificate[] chain,String auth)throws CertificateException{
                if(chain==null||chain.length==0||!MessageDigest.isEqual(want,pin(chain[0])))throw new CertificateException("This is not the relay in the group's signed list");
            }
            @Override public X509Certificate[] getAcceptedIssuers(){return new X509Certificate[0];}
        };
        SSLContext c=SSLContext.getInstance(PROTOCOL);c.init(null,new TrustManager[]{tm},new SecureRandom());return c;
    }
    /**
     * Creates the state folder. On macOS and Linux it is made owner-only (rwx------), so other users
     * of the computer can't read the TLS key or the access code; on Windows it keeps the permissions
     * of the folder it is in (normally the user's own profile).
     */
    static void ensureDirectory(Path dir)throws IOException{
        Files.createDirectories(dir);
        if(Files.getFileStore(dir).supportsFileAttributeView(java.nio.file.attribute.PosixFileAttributeView.class))
            Files.setPosixFilePermissions(dir,java.nio.file.attribute.PosixFilePermissions.fromString("rwx------"));
    }
}
