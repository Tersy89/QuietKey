package app.quietkey;

import static org.junit.Assert.*;

import app.quietkey.relay.RelayCore;
import app.quietkey.relay.RelayServer;
import app.quietkey.relay.RelayTls;
import app.quietkey.relay.RelayWire;
import java.io.IOException;
import java.net.InetAddress;
import java.security.KeyStore;
import org.junit.Test;

/** The relay setting (2.0.1): strict setup-link parsing, and the connection check against the real relay program. */
public final class RelayLinkTest {
    private static final byte[] PIN=new byte[32],CODE=new byte[16];
    static{for(int i=0;i<32;i++)PIN[i]=(byte)i;for(int i=0;i<16;i++)CODE[i]=(byte)(100+i);}

    @Test public void readsTheLinkTheRelayPrints(){
        String link=RelayWire.setupLink("192.168.68.71",8443,PIN,CODE);
        RelayLink l=RelayLink.parse(link);
        assertEquals("192.168.68.71",l.host);assertEquals(8443,l.port);assertArrayEquals(PIN,l.pin());assertTrue(l.hasCode());
        assertEquals(link,l.toLink());assertEquals("192.168.68.71:8443",l.address());
        assertEquals("relay.example.net",RelayLink.parse(RelayWire.setupLink("relay.example.net",443,PIN,CODE)).host);
    }
    @Test public void blankHostNeedsAnAddress(){
        String link=RelayWire.setupLink("",8443,PIN,CODE);
        assertNull(RelayLink.parseAllowingBlankHost(link,null));
        assertEquals("10.0.0.5",RelayLink.parseAllowingBlankHost(link,"10.0.0.5").host);
        try{RelayLink.parse(link);fail();}catch(IllegalArgumentException expected){}
    }
    @Test public void damagedLinksAreRefused(){
        String good=RelayWire.setupLink("10.0.0.5",8443,PIN,CODE);
        for(String bad:new String[]{"","hello",good.replace("enigma-relay:1","enigma-relay:2"),good.replace("8443","0"),good.replace("8443","70000"),good.replace("8443","x"),
                good.replace("pin=","pin=AA"),good.replace("&pin=","&pin=x&pin="),good.replace("10.0.0.5","bad host"),good.replace("10.0.0.5","a/b"),good+"&",good.replace("code=","code=AA")}){
            try{RelayLink.parse(bad);fail("accepted "+bad);}catch(IllegalArgumentException expected){}
        }
    }
    @Test public void connectionCheckReachesARealRelayAndRefusesAWrongKey()throws Exception{
        KeyStore ks=RelayTls.create();byte[] pin=RelayTls.pin(ks);RelayCore core=RelayCore.inMemory(System::currentTimeMillis);
        try(RelayServer server=new RelayServer(core,RelayTls.server(ks),pin,InetAddress.getByName("127.0.0.1"),0)){
            server.start();
            new RelayLink("127.0.0.1",server.port(),pin,CODE).probe(10000);
            assertEquals("the check never uses the setup code",0,core.groupCount());
            byte[] wrong=pin.clone();wrong[0]^=1;
            try{new RelayLink("127.0.0.1",server.port(),wrong,null).probe(10000);fail();}catch(IOException e){assertTrue(e.getMessage(),e.getMessage().contains("doesn't match"));}
        }
    }
    @Test public void unreachableRelayGivesAPlainReason(){
        try{new RelayLink("127.0.0.1",1,PIN,null).probe(3000);fail();}catch(IOException e){assertTrue(e.getMessage(),e.getMessage().startsWith("Couldn't reach"));}
    }
}
