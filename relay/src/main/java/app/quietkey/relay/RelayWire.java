package app.quietkey.relay;

import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import org.bouncycastle.crypto.params.Ed25519PrivateKeyParameters;
import org.bouncycastle.crypto.params.Ed25519PublicKeyParameters;
import org.bouncycastle.crypto.signers.Ed25519Signer;

/**
 * ERL1, the Enigma relay link: bounded frames over a pinned TLS connection, plus the shared
 * pieces both ends need (mailbox IDs, signed access lists, setup links). The relay only ever
 * carries opaque Enigma (ENG6) packages; nothing here touches message encryption.
 *
 * Frame: type (1 byte) + body length (4 bytes, big-endian) + body.
 */
public final class RelayWire {
    private RelayWire(){}

    public static final String VERSION="ERL1";
    public static final int CHALLENGE=0x01,AUTH=0x02,CLAIM=0x03,WELCOME=0x04,
            PUT=0x10,ACCEPTED=0x11,LIST=0x20,ITEMS=0x21,GET=0x22,ITEM=0x23,DONE=0x24,OK=0x25,
            ACCESS=0x30,ERROR=0x7F;
    public static final int ID=16,KEY=32,SIG=64,NONCE=32,PIN=32,TOKEN=32,CODE=16;
    public static final int ROLE_LIMITED=0,ROLE_MEMBER=1,ROLE_ADMIN=2;
    /** Largest package the relay accepts; Enigma content is at most 50 MiB plus headers. */
    public static final int MAX_PACKAGE=64*1024*1024;
    /** A not-yet-registered phone may leave only a small sealed note for the owner. */
    public static final int MAX_LIMITED_PACKAGE=64*1024;
    public static final int MAX_RECIPIENTS=256,MAX_MEMBERS=1000;
    public static final int MAX_PREAUTH_FRAME=4096,MAX_LIMITED_FRAME=MAX_LIMITED_PACKAGE+8192,MAX_FRAME=MAX_PACKAGE+(MAX_RECIPIENTS+2)*ID+64;
    public static final long MIN_HOLD=60L*60*1000,DEFAULT_HOLD=7L*24*60*60*1000,MAX_HOLD=30L*24*60*60*1000;

    public static final int E_BAD_REQUEST=1,E_DENIED=2,E_UNKNOWN_GROUP=3,E_NOT_FOUND=4,E_QUOTA=5,E_TOO_LARGE=6,E_STALE=7,E_BAD_SIGNATURE=8,E_FULL=9;

    private static final SecureRandom RANDOM=new SecureRandom();

    // ---------------------------------------------------------------- frames
    public static final class Frame {
        public final int type;public final byte[] body;
        public Frame(int type,byte[] body){this.type=type;this.body=body;}
    }
    public static void write(DataOutputStream out,int type,byte[] body)throws IOException{
        out.writeByte(type);out.writeInt(body.length);out.write(body);out.flush();
    }
    public static Frame read(DataInputStream in,int max)throws IOException{
        int type=in.read();if(type<0)throw new EOFException();
        int n=in.readInt();if(n<0||n>max)throw new RelayException(E_TOO_LARGE,"Frame too large");
        byte[] b=new byte[n];in.readFully(b);return new Frame(type,b);
    }

    /** Builds a frame body. */
    public static final class Out {
        private final ByteArrayOutputStream b=new ByteArrayOutputStream();
        public Out fixed(byte[] v,int n){if(v==null||v.length!=n)throw new IllegalArgumentException("Expected "+n+" bytes");b.write(v,0,n);return this;}
        public Out raw(byte[] v){b.write(v,0,v.length);return this;}
        public Out u8(int v){b.write(v);return this;}
        public Out u16(int v){b.write(v>>>8);b.write(v);return this;}
        public Out u32(int v){return raw(ByteBuffer.allocate(4).putInt(v).array());}
        public Out u64(long v){return raw(ByteBuffer.allocate(8).putLong(v).array());}
        public byte[] bytes(){return b.toByteArray();}
    }
    /** Reads a frame body strictly: every read is bounded and the body must be fully used. */
    public static final class In {
        private final byte[] b;private int p;
        public In(byte[] b){this.b=b;}
        private void need(int n){if(n<0||b.length-p<n)throw new RelayException(E_BAD_REQUEST,"Truncated frame");}
        public byte[] fixed(int n){need(n);byte[] v=Arrays.copyOfRange(b,p,p+n);p+=n;return v;}
        public int u8(){need(1);return b[p++]&0xff;}
        public int u16(){need(2);int v=((b[p]&0xff)<<8)|(b[p+1]&0xff);p+=2;return v;}
        public int u32(){need(4);int v=ByteBuffer.wrap(b,p,4).getInt();p+=4;return v;}
        public long u64(){need(8);long v=ByteBuffer.wrap(b,p,8).getLong();p+=8;return v;}
        public byte[] rest(){byte[] v=Arrays.copyOfRange(b,p,b.length);p=b.length;return v;}
        public void end(){if(p!=b.length)throw new RelayException(E_BAD_REQUEST,"Unexpected trailing data");}
    }

    // ---------------------------------------------------------------- identifiers
    public static byte[] sha256(byte[]... parts){
        try{MessageDigest d=MessageDigest.getInstance("SHA-256");for(byte[] p:parts)d.update(p);return d.digest();}
        catch(Exception e){throw new IllegalStateException(e);}
    }
    static byte[] label(String s){return (s+"\0").getBytes(StandardCharsets.UTF_8);}
    /** The relay sees this hash, never the Enigma group ID itself. */
    public static byte[] groupHandle(String groupId){return Arrays.copyOf(sha256(label("Enigma/relay/group/v1"),groupId.getBytes(StandardCharsets.UTF_8)),ID);}
    /** A member's mailbox: a hash of its relay key, never its identity key or fingerprint. */
    public static byte[] mailbox(byte[] relayPublic){return Arrays.copyOf(sha256(label("Enigma/relay/mailbox/v1"),relayPublic),ID);}
    public static byte[] random(int n){byte[] b=new byte[n];RANDOM.nextBytes(b);return b;}
    public static String b64(byte[] b){return Base64.getUrlEncoder().withoutPadding().encodeToString(b);}
    public static byte[] un64(String s){return Base64.getUrlDecoder().decode(s);}

    // ---------------------------------------------------------------- Ed25519 relay keys
    /** A relay key pair: 32-byte Ed25519 private seed and public key, separate from the Enigma identity. */
    public static final class KeyPair {
        public final byte[] privateKey,publicKey;
        public KeyPair(byte[] privateKey){this.privateKey=privateKey.clone();this.publicKey=new Ed25519PrivateKeyParameters(privateKey,0).generatePublicKey().getEncoded();}
        public static KeyPair generate(){return new KeyPair(random(KEY));}
        public byte[] sign(byte[] message){Ed25519Signer s=new Ed25519Signer();s.init(true,new Ed25519PrivateKeyParameters(privateKey,0));s.update(message,0,message.length);return s.generateSignature();}
        public byte[] mailbox(){return RelayWire.mailbox(publicKey);}
    }
    public static boolean verify(byte[] publicKey,byte[] message,byte[] signature){
        if(publicKey==null||publicKey.length!=KEY||signature==null||signature.length!=SIG)return false;
        try{Ed25519Signer v=new Ed25519Signer();v.init(false,new Ed25519PublicKeyParameters(publicKey,0));v.update(message,0,message.length);return v.verifySignature(signature);}
        catch(RuntimeException e){return false;}
    }

    /** Signed by a phone to authenticate: bound to this connection's challenge, the relay's TLS pin and the group. */
    public static byte[] authMessage(byte[] nonce,byte[] pin,byte[] group,byte[] relayPublic){
        return new Out().raw(label("Enigma/relay/auth/v1")).fixed(nonce,NONCE).fixed(pin,PIN).fixed(group,ID).fixed(relayPublic,KEY).bytes();
    }
    /** Signed by the owner's new relay admin key to claim a relay with its one-time setup code. */
    public static byte[] claimMessage(byte[] nonce,byte[] pin,byte[] group,byte[] adminPublic,byte[] code){
        return new Out().raw(label("Enigma/relay/claim/v1")).fixed(nonce,NONCE).fixed(pin,PIN).fixed(group,ID).fixed(adminPublic,KEY).fixed(code,CODE).bytes();
    }

    // ---------------------------------------------------------------- access list
    /**
     * Who may use a relay for one group, signed by the owner's relay admin key. Carries the hold
     * time and the hash of the group relay token (the token itself travels only inside the roster).
     */
    public static final class AccessList {
        public final byte[] group;public final long revision,holdMillis;public final byte[] tokenHash;
        public final List<byte[]> members;public final byte[] signature;
        private AccessList(byte[] group,long revision,long holdMillis,byte[] tokenHash,List<byte[]> members,byte[] signature){
            this.group=group;this.revision=revision;this.holdMillis=holdMillis;this.tokenHash=tokenHash;this.members=members;this.signature=signature;
        }
        private static byte[] body(byte[] group,long revision,long holdMillis,byte[] tokenHash,List<byte[]> members){
            Out o=new Out().fixed(group,ID).u64(revision).u64(holdMillis).fixed(tokenHash,32).u16(members.size());
            for(byte[] m:members)o.fixed(m,KEY);return o.bytes();
        }
        private static byte[] signed(byte[] body){return new Out().raw(label("Enigma/relay/access/v1")).raw(body).bytes();}
        public static AccessList sign(KeyPair admin,byte[] group,long revision,long holdMillis,byte[] token,List<byte[]> members){
            checkHold(holdMillis);if(members.size()>MAX_MEMBERS)throw new IllegalArgumentException("Too many members");
            byte[] th=sha256(label("Enigma/relay/token/v1"),token);
            byte[] body=body(group,revision,holdMillis,th,members);
            return new AccessList(group.clone(),revision,holdMillis,th,new ArrayList<>(members),admin.sign(signed(body)));
        }
        public byte[] encode(){return new Out().raw(body(group,revision,holdMillis,tokenHash,members)).fixed(signature,SIG).bytes();}
        public static AccessList parse(byte[] wire){
            In in=new In(wire);byte[] group=in.fixed(ID);long rev=in.u64(),hold=in.u64();byte[] th=in.fixed(32);int n=in.u16();
            if(n>MAX_MEMBERS)throw new RelayException(E_BAD_REQUEST,"Too many members");
            List<byte[]> m=new ArrayList<>(n);for(int i=0;i<n;i++)m.add(in.fixed(KEY));
            byte[] sig=in.fixed(SIG);in.end();
            try{checkHold(hold);}catch(IllegalArgumentException e){throw new RelayException(E_BAD_REQUEST,e.getMessage());}
            return new AccessList(group,rev,hold,th,m,sig);
        }
        public boolean verify(byte[] adminPublic){return RelayWire.verify(adminPublic,signed(body(group,revision,holdMillis,tokenHash,members)),signature);}
        public boolean tokenMatches(byte[] token){return token!=null&&MessageDigest.isEqual(tokenHash,sha256(label("Enigma/relay/token/v1"),token));}
        public boolean contains(byte[] relayPublic){for(byte[] m:members)if(Arrays.equals(m,relayPublic))return true;return false;}
    }
    static void checkHold(long hold){if(hold<MIN_HOLD||hold>MAX_HOLD)throw new IllegalArgumentException("Hold time must be between 1 hour and 30 days");}

    // ---------------------------------------------------------------- setup link
    /** What the setup QR carries. The host may be blank when the relay does not know its public name. */
    public static String setupLink(String host,int port,byte[] pin,byte[] code){
        return "enigma-relay:1?host="+(host==null?"":host)+"&port="+port+"&pin="+b64(pin)+"&code="+b64(code);
    }
}
