package app.quietkey;

import static org.junit.Assert.*;

import app.quietkey.relay.RelayCore;
import app.quietkey.relay.RelayServer;
import app.quietkey.relay.RelayTls;
import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.util.*;
import org.junit.*;

/**
 * 2.1.0 (stage R2): a real ENG6 message from one member to two others through the real relay
 * program over pinned TLS 1.3, as the app sends and collects it; plus the relay notes.
 */
public final class RelayEndToEndTest {
    private static final class Member {
        final Identity id;final KeyPools pools=new KeyPools();final String fp;
        Member(Entropy e){id=Identity.generate(e);fp=id.fingerprint();}
    }
    Entropy entropy;Protocol.Group group;Member alex,sam,jo,outsider;long now;
    KeyStore ks;byte[] pin;RelayCore core;RelayServer server;RelayLink link;

    @Before public void setup()throws Exception{
        entropy=new Entropy();entropy.addCamera(new byte[32]);entropy.addMotion(1,7L,new float[]{0.1f,9.8f,0.2f});now=System.currentTimeMillis();
        alex=new Member(entropy);sam=new Member(entropy);jo=new Member(entropy);outsider=new Member(entropy);
        group=new Protocol.Group(UUID.randomUUID().toString(),"Family",Protocol.random(32),now+KeyPools.DAY*3650,alex.fp);
        for(Member m:new Member[]{alex,sam,jo})group.members.put(m.fp,Protocol.b64(m.id.publicKey.encode()));
        for(Member x:new Member[]{alex,sam,jo})for(Member y:new Member[]{alex,sam,jo})if(x!=y){
            y.pools.setTheirBackup(x.fp,x.id.publicKey,x.pools.backup(x.id,entropy,now));
            y.pools.addTheirs(x.fp,x.id.publicKey,x.pools.issue(x.id,entropy,y.fp,KeyPools.POOL,now));
        }
        ks=RelayTls.create();pin=RelayTls.pin(ks);core=RelayCore.inMemory(System::currentTimeMillis);
        server=new RelayServer(core,RelayTls.server(ks),pin,InetAddress.getByName("127.0.0.1"),0);server.start();
        link=new RelayLink("127.0.0.1",server.port(),pin,core.accessCode());
    }
    @After public void stop(){server.close();}

    private byte[] seal(Member from,SealedProtocol.Content c,Member... to)throws Exception{
        List<SealedProtocol.Recipient> list=new ArrayList<>();
        for(Member m:to)list.add(new SealedProtocol.Recipient(m.id.publicKey,from.pools.theirBackup(m.fp),from.pools.take(m.fp),from.pools.issue(from.id,entropy,m.fp,KeyPools.REFILL,now)));
        return SealedProtocol.seal(group,from.id,from.pools.backup(from.id,entropy,now),list,c,new byte[0],entropy);
    }
    private void put(byte[] packet,Member... to)throws Exception{
        List<byte[]> boxes=new ArrayList<>();for(Member m:to)boxes.add(link.mailboxOf(m.id.publicKey.sign));
        try(RelayLink.Session s=link.send(10000)){s.put(Base64.getUrlDecoder().decode(SealedProtocol.idOf(packet)),boxes,RelayLink.pad(packet));}
    }
    private List<SealedProtocol.Opened> collect(Member m)throws Exception{
        List<SealedProtocol.Opened> out=new ArrayList<>();
        try(RelayLink.Session s=link.mailbox(m.id,10000)){
            for(RelayLink.Item item:s.await(2)){
                SealedProtocol.Opened o=SealedProtocol.open(group,m.id,m.pools,RelayLink.unpad(s.get(item.id)));SealedProtocol.accept(group,m.pools,o);out.add(o);s.done(item.id);
            }
        }
        return out;
    }

    @Test public void aMessageGoesThroughTheRelayToEachRecipientAndIsDeleted()throws Exception{
        String text="Dinner at ours Saturday? 6pm";
        byte[] packet=seal(alex,new SealedProtocol.Content(Inbox.TEXT_NAME,Inbox.TEXT_MIME,text.getBytes(StandardCharsets.UTF_8),0,false,true,null),sam,jo);
        put(packet,sam,jo);
        assertEquals(1,core.itemCount());
        assertTrue("an outsider's mailbox is empty",collect(outsider).isEmpty());
        List<SealedProtocol.Opened> s=collect(sam);assertEquals(1,s.size());assertEquals(text,new String(s.get(0).body,StandardCharsets.UTF_8));assertEquals(alex.fp,s.get(0).sender);assertTrue(s.get(0).everyone);
        assertEquals("kept until Jo collects too",1,core.itemCount());
        List<SealedProtocol.Opened> j=collect(jo);assertEquals(1,j.size());assertEquals(text,new String(j.get(0).body,StandardCharsets.UTF_8));
        assertEquals(0,core.itemCount());assertEquals(0,core.totalBytes());
        assertTrue("collected once",collect(sam).isEmpty());
    }
    @Test public void notesTravelAsOrdinaryPackagesAndParseStrictly()throws Exception{
        String pinText=link.pinText();
        put(seal(sam,new SealedProtocol.Content(RelayControl.NAME,RelayControl.MIME,RelayControl.onRelay(pinText),0,false),alex),alex);
        SealedProtocol.Opened o=collect(alex).get(0);
        assertTrue(RelayControl.is(o.name,o.mime));assertEquals(sam.fp,o.sender);
        RelayControl n=RelayControl.parse(o.body);assertEquals(RelayControl.RELAY,n.type);assertEquals(pinText,n.pin);
        RelayControl got=RelayControl.parse(RelayControl.got(Arrays.asList("AAAAAAAAAAAAAAAAAAAAAA","BBBBBBBBBBBBBBBBBBBBBB")));
        assertEquals(RelayControl.GOT,got.type);assertEquals(2,got.ids.size());
        for(String bad:new String[]{"","relay","relay\nshort","relay\n"+pinText+"\nextra","got","got\n../x","hello\n"+pinText})
            try{RelayControl.parse(bad.getBytes(StandardCharsets.UTF_8));fail(bad);}catch(SecurityException expected){}
        assertFalse(RelayControl.is(Inbox.TEXT_NAME,Inbox.TEXT_MIME));
    }
    @Test public void theRelayCannotTellAMessageFromANote()throws Exception{
        byte[] msg=RelayLink.pad(seal(alex,new SealedProtocol.Content(Inbox.TEXT_NAME,Inbox.TEXT_MIME,"ok".getBytes(StandardCharsets.UTF_8),0,false),sam));
        byte[] note=RelayLink.pad(seal(alex,new SealedProtocol.Content(RelayControl.NAME,RelayControl.MIME,RelayControl.onRelay(link.pinText()),0,false),sam));
        assertEquals("same padded size",msg.length,note.length);
    }
}
