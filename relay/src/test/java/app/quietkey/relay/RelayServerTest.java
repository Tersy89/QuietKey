package app.quietkey.relay;

import static app.quietkey.relay.RelayWire.*;
import static org.junit.Assert.*;

import java.net.InetAddress;
import java.security.KeyStore;
import java.util.List;
import org.junit.*;

/** The relay over real pinned TLS 1.3 on localhost, driven by RelayClient as phones would. */
public final class RelayServerTest {
    static final String HOST="127.0.0.1";static final int T=10000;
    RelayCore core;RelayServer server;byte[] pin,code;KeyPair sam,jo;

    @Before public void start()throws Exception{
        KeyStore ks=RelayTls.create();pin=RelayTls.pin(ks);
        core=RelayCore.inMemory(System::currentTimeMillis);code=core.accessCode();
        server=new RelayServer(core,RelayTls.server(ks),pin,InetAddress.getByName(HOST),0);server.start();
        sam=KeyPair.generate();jo=KeyPair.generate();
    }
    @After public void stop(){server.close();}

    @Test public void aMessageTravelsAnonymouslyAndIsDeletedWhenCollected()throws Exception{
        byte[] id=random(ID),pkg=random(200_000),joBox=mailbox(pin,jo.publicKey);
        try(RelayClient s=RelayClient.sender(HOST,server.port(),pin,code,T)){
            assertEquals(MODE_SEND,s.mode);
            s.put(id,List.of(joBox),pkg);s.put(id,List.of(joBox),pkg); // a retry is accepted, not duplicated
        }
        try(RelayClient other=RelayClient.mailbox(HOST,server.port(),pin,code,sam,T)){
            assertTrue(other.list().isEmpty());
            try{other.get(id);fail();}catch(RelayException e){assertEquals(E_NOT_FOUND,e.code);}
        }
        try(RelayClient j=RelayClient.mailbox(HOST,server.port(),pin,code,jo,T)){
            assertEquals(MODE_MAILBOX,j.mode);assertArrayEquals(joBox,j.mailbox);
            List<RelayClient.Listed> l=j.await(5);assertEquals(1,l.size());assertEquals(pkg.length,l.get(0).size);
            assertArrayEquals(pkg,j.get(id));j.done(id);assertTrue(j.list().isEmpty());
        }
        assertEquals(0,core.itemCount());
    }
    @Test public void longPollReturnsAsSoonAsSomethingArrives()throws Exception{
        try(RelayClient j=RelayClient.mailbox(HOST,server.port(),pin,code,jo,T)){
            Thread t=new Thread(()->{try{Thread.sleep(300);try(RelayClient s=RelayClient.sender(HOST,server.port(),pin,code,T)){s.put(random(ID),List.of(j.mailbox),random(10));}}catch(Exception e){throw new RuntimeException(e);}});
            t.start();long start=System.currentTimeMillis();
            assertEquals(1,j.await(20).size());assertTrue(System.currentTimeMillis()-start<10000);t.join();
        }
    }
    @Test public void wrongAccessCodeIsRefused()throws Exception{
        try{RelayClient.sender(HOST,server.port(),pin,random(CODE),T).close();fail();}catch(RelayException e){assertEquals(E_DENIED,e.code);}
        try{RelayClient.mailbox(HOST,server.port(),pin,random(CODE),sam,T).close();fail();}catch(RelayException e){assertEquals(E_DENIED,e.code);}
    }
    @Test public void aSenderCannotReadAnyMailbox()throws Exception{
        try(RelayClient s=RelayClient.sender(HOST,server.port(),pin,code,T)){
            try{s.list();fail();}catch(RelayException e){assertEquals(E_DENIED,e.code);}
        }
    }
    @Test public void aPhoneRefusesARelayWithTheWrongKey()throws Exception{
        try{RelayClient.sender(HOST,server.port(),random(PIN),code,T).close();fail();}catch(Exception e){assertFalse(e instanceof RelayException);}
    }
}
