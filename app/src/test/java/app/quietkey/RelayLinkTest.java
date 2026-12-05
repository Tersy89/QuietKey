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

/** The relay (2.0.1 setting, 2.1.0 ERL2): strict link parsing, and the app's client against the real relay program. */
public final class RelayLinkTest {
    private static final byte[] PIN=new byte[32],CODE=new byte[16];
    static{for(int i=0;i<32;i++)PIN[i]=(byte)i;for(int i=0;i<16;i++)CODE[i]=(byte)(100+i);}

    @Test public void readsTheLinkTheRelayPrints(){
        String link=RelayWire.joinLink("192.168.68.71",8443,PIN,CODE);
        RelayLink l=RelayLink.parse(link);
        assertEquals("192.168.68.71",l.host);assertEquals(8443,l.port);assertArrayEquals(PIN,l.pin());assertTrue(l.hasCode());
        assertEquals(link,l.toLink());assertEquals("192.168.68.71:8443",l.address());
        assertEquals("relay.example.net",RelayLink.parse(RelayWire.joinLink("relay.example.net",443,PIN,CODE)).host);
    }
    @Test public void blankHostNeedsAnAddress(){
        String link=RelayWire.joinLink("",8443,PIN,CODE);
        assertNull(RelayLink.parseAllowingBlankHost(link,null));
        assertEquals("10.0.0.5",RelayLink.parseAllowingBlankHost(link,"10.0.0.5").host);
        try{RelayLink.parse(link);fail();}catch(IllegalArgumentException expected){}
    }
    @Test public void damagedLinksAreRefused(){
        String good=RelayWire.joinLink("10.0.0.5",8443,PIN,CODE);
        for(String bad:new String[]{"","hello",good.replace("enigma-relay:1","enigma-relay:2"),good.replace("8443","0"),good.replace("8443","70000"),good.replace("8443","x"),
                good.replace("pin=","pin=AA"),good.replace("&pin=","&pin=x&pin="),good.replace("10.0.0.5","bad host"),good.replace("10.0.0.5","a/b"),good+"&",good.replace("code=","code=AA")}){
            try{RelayLink.parse(bad);fail("accepted "+bad);}catch(IllegalArgumentException expected){}
        }
    }
    static Identity identity(){Entropy e=new Entropy();e.addCamera(RelayWire.random(32));e.addMotion(1,System.nanoTime(),new float[]{0.1f,9.8f,0.2f});return Identity.generate(e);}

    @Test public void connectionCheckReachesARealRelayAndRefusesAWrongKeyOrCode()throws Exception{
        KeyStore ks=RelayTls.create();byte[] pin=RelayTls.pin(ks);RelayCore core=RelayCore.inMemory(System::currentTimeMillis);
        try(RelayServer server=new RelayServer(core,RelayTls.server(ks),pin,InetAddress.getByName("127.0.0.1"),0)){
            server.start();
            new RelayLink("127.0.0.1",server.port(),pin,core.accessCode()).probe(10000);
            assertEquals(0,core.itemCount());
            try{new RelayLink("127.0.0.1",server.port(),pin,CODE).probe(10000);fail();}catch(RelayLink.Refused e){assertTrue(e.getMessage(),e.getMessage().contains("access code"));}
            try{new RelayLink("127.0.0.1",server.port(),pin,null).probe(10000);fail();}catch(IOException e){assertTrue(e.getMessage(),e.getMessage().contains("no access code"));}
            byte[] wrong=pin.clone();wrong[0]^=1;
            try{new RelayLink("127.0.0.1",server.port(),wrong,core.accessCode()).probe(10000);fail();}catch(IOException e){assertTrue(e.getMessage(),e.getMessage().contains("doesn't match"));}
        }
    }
    @Test public void aPaddedPackageTravelsToTheRightMailboxOnly()throws Exception{
        KeyStore ks=RelayTls.create();byte[] pin=RelayTls.pin(ks);RelayCore core=RelayCore.inMemory(System::currentTimeMillis);
        Identity sam=identity(),jo=identity();
        try(RelayServer server=new RelayServer(core,RelayTls.server(ks),pin,InetAddress.getByName("127.0.0.1"),0)){
            server.start();RelayLink l=new RelayLink("127.0.0.1",server.port(),pin,core.accessCode());
            byte[] packet=RelayWire.random(3000),id=RelayWire.random(16);
            byte[] joBox=l.mailboxOf(jo.publicKey.sign);
            assertArrayEquals("the relay and the app derive the same mailbox",RelayWire.mailbox(pin,jo.publicKey.sign),joBox);
            try(RelayLink.Session s=l.send(10000)){s.put(id,java.util.List.of(joBox),RelayLink.pad(packet));}
            try(RelayLink.Session s=l.mailbox(sam,10000)){assertTrue(s.await(0).isEmpty());try{s.get(id);fail();}catch(RelayLink.Refused e){assertEquals(4,e.code);}}
            try(RelayLink.Session s=l.mailbox(jo,10000)){
                java.util.List<RelayLink.Item> items=s.await(5);assertEquals(1,items.size());assertEquals(4096,items.get(0).size);
                assertArrayEquals(packet,RelayLink.unpad(s.get(id)));s.done(id);assertTrue(s.await(0).isEmpty());
            }
            assertEquals(0,core.itemCount());
        }
    }
    @Test public void paddingHidesTheExactSize()throws Exception{
        assertEquals(1024,RelayLink.pad(new byte[1]).length);assertEquals(1024,RelayLink.pad(new byte[1020]).length);
        assertEquals(2048,RelayLink.pad(new byte[1021]).length);assertEquals(2*1024*1024,RelayLink.pad(new byte[1024*1024]).length);
        byte[] p=RelayWire.random(5000);assertArrayEquals(p,RelayLink.unpad(RelayLink.pad(p)));
        byte[] bad=RelayLink.pad(p);bad[0]=0x7f;try{RelayLink.unpad(bad);fail();}catch(IOException expected){}
    }
    @Test public void unreachableRelayGivesAPlainReason(){
        try{new RelayLink("127.0.0.1",1,PIN,CODE).probe(3000);fail();}catch(IOException e){assertTrue(e.getMessage(),e.getMessage().startsWith("Couldn't reach"));}
    }
    /** 2.3.0: the QR a phone shows to share its relay scans back to the same relay, key and access code. */
    @Test public void aSharedRelayQrScansBackToTheSameLink()throws Exception{
        RelayLink l=new RelayLink("192.168.68.56",8443,Protocol.random(32),Protocol.random(16));
        for(int side:new int[]{300,640}){
            RelayLink back=RelayLink.parse(QrImage.decode(QrImage.encode(l.toLink(),side)));
            assertEquals(l.address(),back.address());assertEquals(l.pinText(),back.pinText());assertArrayEquals(l.code(),back.code());
        }
    }
}
