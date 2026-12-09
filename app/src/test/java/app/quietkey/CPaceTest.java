package app.quietkey;

import org.junit.Test;
import java.nio.charset.StandardCharsets;
import static org.junit.Assert.*;

/** CPACE-X25519-SHA512 against the test vectors in draft-irtf-cfrg-cpace-21, appendix B.1. */
public final class CPaceTest {
    private static byte[] hex(String s){byte[] out=new byte[s.length()/2];for(int i=0;i<out.length;i++)out[i]=(byte)Integer.parseInt(s.substring(2*i,2*i+2),16);return out;}
    private static String hex(byte[] b){StringBuilder s=new StringBuilder();for(byte x:b)s.append(String.format("%02x",x&255));return s.toString();}
    private static byte[] ascii(String s){return s.getBytes(StandardCharsets.US_ASCII);}

    private static final byte[] PRS=ascii("Password"),CI=hex("0b415f696e69746961746f720b425f726573706f6e646572"),SID=hex("7e4b4791d6a8ef019b936c79fb7f2c57");
    private static final String G="d04bf6d41f6a289632a2e929fa29bebd51092512a7829fdde7d314b62f05a73f";
    private static final String YA_SCALAR="21b4f4bd9e64ed355c3eb676a28ebedaf6d8f17bdc365995b319097153044080",YA="1d13c89278cdadd826f6d8d7f887701430f8380ddc17611cdd6dc989ce0c9f32";
    private static final String YB_SCALAR="848b0779ff415f0af4ea14df9dd1d3c29ac41d836c7808896c4eba19c51ac40a",YB="248cccf6d5cdc3646f0ad593f9e6cef4e69d4945f8372e623512ecea32185623";
    private static final String K="5b067effbdc0b2a0e1d907b21ebb25cfedb96a852179a847c37e43ee71322c6b";
    private static final String ISK="6e19b875f7a561d6b3ca3dbb9ef42ac55de3e717881018204b8922b4d5e53bb2aa82c300bea7b65d2b671da71922ddf6472301b79bc270adfa8bf413285f2263";

    @Test public void lengthPrefixMatchesDraft(){
        assertEquals("00",hex(CPace.prepend(new byte[0])));assertEquals("0431323334",hex(CPace.prepend(ascii("1234"))));
        assertEquals(128,CPace.prepend(new byte[127]).length);
        byte[] long128=CPace.prepend(new byte[128]);assertEquals(130,long128.length);assertEquals((byte)0x80,long128[0]);assertEquals((byte)0x01,long128[1]);
    }
    @Test public void generatorMatchesDraft()throws Exception{
        assertEquals(G,hex(CPace.generator(PRS,CI,SID)));
        // The intermediate value from the draft: hash, with bit 255 cleared, mapped by Elligator2.
        assertEquals(G,hex(CPace.elligator2(hex("03998087bdb1a2617bbe25ef5a7c18cd4f84f902328701790958755ee4aed1d3"))));
    }
    @Test public void messagesSharedPointAndSessionKeyMatchDraft()throws Exception{
        byte[] g=CPace.generator(PRS,CI,SID),ya=CPace.scalarMult(hex(YA_SCALAR),g),yb=CPace.scalarMult(hex(YB_SCALAR),g);
        assertEquals(YA,hex(ya));assertEquals(YB,hex(yb));
        byte[] k1=CPace.scalarMult(hex(YA_SCALAR),yb),k2=CPace.scalarMult(hex(YB_SCALAR),ya);
        assertEquals(K,hex(k1));assertEquals(K,hex(k2));
        assertEquals(ISK,hex(CPace.sessionKey(SID,k1,ya,ascii("ADa"),yb,ascii("ADb"))));
    }
    @Test public void lowOrderPointsAreRefusedAndOthersMatchDraft(){
        byte[] s=hex("af46e36bf0527c9d3b16154b82465edd62144c0ac1fc5a18506a2244ba449aff");
        String[] refused={
            "0000000000000000000000000000000000000000000000000000000000000000","0100000000000000000000000000000000000000000000000000000000000000",
            "ecffffffffffffffffffffffffffffffffffffffffffffffffffffffffffff7f","e0eb7a7c3b41b8ae1656e3faf19fc46ada098deb9c32b1fd866205165f49b800",
            "5f9c95bca3508c24b1d0b1559c83ef5b04445cc4581c8e86d8224eddd09f1157","edffffffffffffffffffffffffffffffffffffffffffffffffffffffffffff7f",
            "eeffffffffffffffffffffffffffffffffffffffffffffffffffffffffffff7f"};
        for(String u:refused)assertThrows(u,SecurityException.class,()->CPace.scalarMult(s,hex(u)));
        String[][] valid={
            {"daffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffff","d8e2c776bbacd510d09fd9278b7edcd25fc5ae9adfba3b6e040e8d3b71b21806"},
            {"dbffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffff","c85c655ebe8be44ba9c0ffde69f2fe10194458d137f09bbff725ce58803cdb38"},
            {"d9ffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffff","db64dafa9b8fdd136914e61461935fe92aa372cb056314e1231bc4ec12417456"},
            {"cdeb7a7c3b41b8ae1656e3faf19fc46ada098deb9c32b1fd866205165f49b880","e062dcd5376d58297be2618c7498f55baa07d7e03184e8aada20bca28888bf7a"},
            {"4c9c95bca3508c24b1d0b1559c83ef5b04445cc4581c8e86d8224eddd09f11d7","993c6ad11c4c29da9a56f7691fd0ff8d732e49de6250b6c2e80003ff4629a175"}};
        for(String[] v:valid)assertEquals(v[0],v[1],hex(CPace.scalarMult(s,hex(v[0]))));
        assertThrows(SecurityException.class,()->CPace.scalarMult(s,new byte[31]));
    }
}
