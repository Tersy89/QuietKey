package app.quietkey.relay;

import static app.quietkey.relay.RelayWire.*;
import static org.junit.Assert.*;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.net.InetAddress;
import java.security.KeyStore;
import java.util.List;
import javax.net.ssl.SSLSocket;
import org.junit.*;

/** The relay over real pinned TLS 1.3 on localhost, driven by RelayClient as a phone would. */
public final class RelayServerTest {
    static final String HOST="127.0.0.1";static final int T=10000;
    RelayCore core;RelayServer server;byte[] pin,group,token;KeyPair owner,sam,jo;

    @Before public void start()throws Exception{
        KeyStore ks=RelayTls.create();pin=RelayTls.pin(ks);
        core=RelayCore.inMemory(System::currentTimeMillis);
        server=new RelayServer(core,RelayTls.server(ks),pin,InetAddress.getByName(HOST),0);server.start();
        owner=KeyPair.generate();sam=KeyPair.generate();jo=KeyPair.generate();group=groupHandle("group-family");token=random(TOKEN);
    }
    @After public void stop(){server.close();}

    void setUpGroup(KeyPair... members)throws Exception{
        try(RelayClient admin=RelayClient.claim(HOST,server.port(),pin,group,owner,core.newSetupCode(),T)){
            assertEquals(ROLE_ADMIN,admin.role);
            admin.access(AccessList.sign(owner,group,1,DEFAULT_HOLD,token,java.util.Arrays.stream(members).map(k->k.publicKey).toList()));
        }
    }

    @Test public void ownerSetsUpAndAMessageTravelsAndIsDeleted()throws Exception{
        setUpGroup(sam,jo);
        byte[] id=random(ID),eng5=random(200_000);
        try(RelayClient s=RelayClient.connect(HOST,server.port(),pin,group,sam,null,T)){
            assertEquals(ROLE_MEMBER,s.role);assertArrayEquals(sam.mailbox(),s.mailbox);
            s.put(id,List.of(jo.mailbox(),owner.mailbox()),eng5);
            s.put(id,List.of(jo.mailbox(),owner.mailbox()),eng5); // a retry is accepted, not duplicated
        }
        assertEquals(1,core.itemCount());
        for(KeyPair k:new KeyPair[]{jo,owner}){
            try(RelayClient c=RelayClient.connect(HOST,server.port(),pin,group,k,null,T)){
                List<RelayClient.Listed> l=c.list();assertEquals(1,l.size());assertEquals(eng5.length,l.get(0).size);
                assertArrayEquals(eng5,c.get(id));c.done(id);
                assertTrue(c.list().isEmpty());
                RelayException e=assertThrows(RelayException.class,()->c.get(id));assertEquals(E_NOT_FOUND,e.code);
            }
        }
        assertEquals(0,core.itemCount());assertEquals(0,core.totalBytes());
    }

    @Test public void newcomerRegistersThroughTheOwner()throws Exception{
        setUpGroup(sam);KeyPair newcomer=KeyPair.generate();byte[] note=random(ID);
        RelayException denied=assertThrows(RelayException.class,()->RelayClient.connect(HOST,server.port(),pin,group,newcomer,null,T));
        assertEquals(E_DENIED,denied.code);
        try(RelayClient n=RelayClient.connect(HOST,server.port(),pin,group,newcomer,token,T)){
            assertEquals(ROLE_LIMITED,n.role);
            RelayException e=assertThrows(RelayException.class,()->n.put(random(ID),List.of(sam.mailbox()),new byte[10]));assertEquals(E_DENIED,e.code);
            n.put(note,List.of(owner.mailbox()),new byte[500]);
        }
        try(RelayClient admin=RelayClient.connect(HOST,server.port(),pin,group,owner,null,T)){
            assertEquals(1,admin.list().size());admin.get(note);admin.done(note);
            admin.access(AccessList.sign(owner,group,2,DEFAULT_HOLD,token,List.of(sam.publicKey,newcomer.publicKey)));
        }
        try(RelayClient n=RelayClient.connect(HOST,server.port(),pin,group,newcomer,null,T)){assertEquals(ROLE_MEMBER,n.role);n.put(random(ID),List.of(sam.mailbox()),new byte[10]);}
    }

    @Test public void aRelayWithAnotherKeyIsRefusedByThePhone()throws Exception{
        setUpGroup(sam);
        assertThrows(Exception.class,()->RelayClient.connect(HOST,server.port(),random(RelayWire.PIN),group,sam,null,T));
    }

    @Test public void oversizedOrMisplacedFramesEndTheConnection()throws Exception{
        setUpGroup(sam);
        try(SSLSocket s=(SSLSocket)RelayTls.pinnedClient(pin).getSocketFactory().createSocket(HOST,server.port())){
            s.setSoTimeout(T);DataInputStream in=new DataInputStream(s.getInputStream());DataOutputStream out=new DataOutputStream(s.getOutputStream());
            assertEquals(CHALLENGE,read(in,MAX_PREAUTH_FRAME).type);
            out.writeByte(AUTH);out.writeInt(1_000_000);out.flush();   // larger than any pre-authentication frame
            Frame f=read(in,MAX_PREAUTH_FRAME);assertEquals(ERROR,f.type);assertEquals(E_TOO_LARGE,f.body[0]);
            assertEquals(-1,in.read());
        }
        try(SSLSocket s=(SSLSocket)RelayTls.pinnedClient(pin).getSocketFactory().createSocket(HOST,server.port())){
            s.setSoTimeout(T);DataInputStream in=new DataInputStream(s.getInputStream());DataOutputStream out=new DataOutputStream(s.getOutputStream());
            read(in,MAX_PREAUTH_FRAME);
            write(out,LIST,new byte[0]);                                 // a request before authenticating
            Frame f=read(in,MAX_PREAUTH_FRAME);assertEquals(ERROR,f.type);assertEquals(E_BAD_REQUEST,f.body[0]);
            assertEquals(-1,in.read());
        }
    }

    @Test public void setupQrIsRenderedForTheLink()throws Exception{
        String link=setupLink("relay.example.org",8443,pin,random(CODE));
        assertTrue(link.startsWith("enigma-relay:1?host=relay.example.org&port=8443&pin="));
        String qr=RelayMain.qr(link);assertTrue(qr.lines().count()>15);
    }
}
