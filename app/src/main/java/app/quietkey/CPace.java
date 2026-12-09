package app.quietkey;

import java.io.ByteArrayOutputStream;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Arrays;
import org.bouncycastle.math.ec.rfc7748.X25519;

/**
 * CPace, a balanced password-authenticated key exchange (draft-irtf-cfrg-cpace-21), in the
 * CPACE-X25519-SHA512 suite with the initiator/responder transcript. Two people who share a
 * passphrase each send one public value; the values reveal nothing a guess can be tested against,
 * and someone who tampers gets one guess per exchange.
 *
 * Checked against the draft's appendix B.1 test vectors in CPaceTest. The Elligator2 map uses
 * BigInteger and is not constant-time; the input is a hash of the passphrase computed on the
 * user's own phone while they type it.
 */
public final class CPace {
    private CPace(){}
    private static final byte[] DSI="CPace255".getBytes(StandardCharsets.US_ASCII),DSI_ISK="CPace255_ISK".getBytes(StandardCharsets.US_ASCII);
    private static final int HASH_BLOCK=128; // SHA-512 input block
    private static final BigInteger P=BigInteger.ONE.shiftLeft(255).subtract(BigInteger.valueOf(19)),A=BigInteger.valueOf(486662),TWO=BigInteger.valueOf(2);

    /** The secret generator for this passphrase, channel and session: Elligator2(SHA-512(generator string)). */
    public static byte[] generator(byte[] prs,byte[] ci,byte[] sid)throws Exception{
        int pad=Math.max(0,HASH_BLOCK-1-prepend(prs).length-prepend(DSI).length);
        byte[] string=lvCat(DSI,prs,new byte[pad],ci,sid),hash=MessageDigest.getInstance("SHA-512").digest(string);
        try{return elligator2(Arrays.copyOf(hash,32));}finally{Arrays.fill(string,(byte)0);Arrays.fill(hash,(byte)0);}
    }
    /** X25519(scalar, point); a low-order point (all-zero result) is refused, as the draft requires. */
    public static byte[] scalarMult(byte[] scalar,byte[] point){
        if(scalar==null||scalar.length!=32||point==null||point.length!=32)throw new SecurityException("Invalid joining file");
        byte[] out=new byte[32];X25519.scalarMult(scalar,0,point,0,out,0);
        int any=0;for(byte b:out)any|=b;if(any==0)throw new SecurityException("Invalid joining file");return out;
    }
    /** The 64-byte session key: SHA-512(lv_cat("CPace255_ISK", sid, K) || lv_cat(Ya, ADa) || lv_cat(Yb, ADb)). */
    public static byte[] sessionKey(byte[] sid,byte[] k,byte[] ya,byte[] ada,byte[] yb,byte[] adb)throws Exception{
        byte[] head=lvCat(DSI_ISK,sid,k);MessageDigest sha=MessageDigest.getInstance("SHA-512");
        try{sha.update(head);sha.update(lvCat(ya,ada));sha.update(lvCat(yb,adb));return sha.digest();}finally{Arrays.fill(head,(byte)0);}
    }

    /** RFC 9380 map_to_curve_elligator2 for curve25519 (Z = 2), returning the Montgomery u-coordinate. */
    static byte[] elligator2(byte[] element){
        byte[] le=element.clone();le[31]&=0x7f; // decodeUCoordinate: drop the top bit
        BigInteger r=fromLittleEndian(le).mod(P),d=BigInteger.ONE.add(TWO.multiply(r).multiply(r)).mod(P);
        BigInteger x1=d.signum()==0?A.negate().mod(P):A.negate().multiply(d.modInverse(P)).mod(P);
        BigInteger gx1=x1.multiply(x1).multiply(x1).add(A.multiply(x1).multiply(x1)).add(x1).mod(P);
        boolean square=gx1.signum()==0||gx1.modPow(P.subtract(BigInteger.ONE).shiftRight(1),P).equals(BigInteger.ONE);
        BigInteger x=square?x1:x1.negate().subtract(A).mod(P);
        Arrays.fill(le,(byte)0);return toLittleEndian(x);
    }
    private static BigInteger fromLittleEndian(byte[] le){byte[] be=new byte[le.length];for(int i=0;i<le.length;i++)be[i]=le[le.length-1-i];try{return new BigInteger(1,be);}finally{Arrays.fill(be,(byte)0);}}
    private static byte[] toLittleEndian(BigInteger value){byte[] be=value.toByteArray(),le=new byte[32];for(int i=0;i<be.length&&i<32;i++)le[i]=be[be.length-1-i];Arrays.fill(be,(byte)0);return le;}
    /** LEB128 length, then the data. */
    static byte[] prepend(byte[] data){
        ByteArrayOutputStream out=new ByteArrayOutputStream();int length=data.length;
        do{out.write(length<128?length:(length&0x7f)|0x80);length>>>=7;}while(length!=0);
        out.write(data,0,data.length);return out.toByteArray();
    }
    static byte[] lvCat(byte[]... parts){ByteArrayOutputStream out=new ByteArrayOutputStream();for(byte[] part:parts){byte[] p=prepend(part);out.write(p,0,p.length);}return out.toByteArray();}
}
