package app.quietkey.relay;

import static app.quietkey.relay.RelayWire.*;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.Closeable;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import javax.net.ssl.SSLSocket;

/**
 * The phone's side of ERL1. Used by the tests now and by the app in stage R2. It connects only to
 * the relay whose TLS key matches the pin, then authenticates with a relay key (or claims a new
 * relay with the owner's admin key and a setup code).
 */
public final class RelayClient implements Closeable {
    public final int role;public final byte[] mailbox;
    private final SSLSocket socket;private final DataInputStream in;private final DataOutputStream out;

    private RelayClient(SSLSocket socket,DataInputStream in,DataOutputStream out,int role,byte[] mailbox){
        this.socket=socket;this.in=in;this.out=out;this.role=role;this.mailbox=mailbox;
    }

    /** Connects and authenticates. Pass the group relay token only before this phone is registered. */
    public static RelayClient connect(String host,int port,byte[] pin,byte[] group,KeyPair key,byte[] token,int timeoutMs)throws Exception{
        return open(host,port,pin,timeoutMs,(nonce)->{
            Out o=new Out().fixed(group,ID).fixed(key.publicKey,KEY);
            if(token==null)o.u8(0);else o.u8(1).fixed(token,TOKEN);
            return new Frame(AUTH,o.fixed(key.sign(authMessage(nonce,pin,group,key.publicKey)),SIG).bytes());
        });
    }
    /** The owner's phone claims a fresh relay for a group with the setup code from its QR. */
    public static RelayClient claim(String host,int port,byte[] pin,byte[] group,KeyPair admin,byte[] code,int timeoutMs)throws Exception{
        return open(host,port,pin,timeoutMs,(nonce)->new Frame(CLAIM,new Out().fixed(group,ID).fixed(admin.publicKey,KEY).fixed(code,CODE)
                .fixed(admin.sign(claimMessage(nonce,pin,group,admin.publicKey,code)),SIG).bytes()));
    }
    private interface Hello{Frame make(byte[] nonce);}
    private static RelayClient open(String host,int port,byte[] pin,int timeoutMs,Hello hello)throws Exception{
        SSLSocket s=(SSLSocket)RelayTls.pinnedClient(pin).getSocketFactory().createSocket();
        try{
            s.setEnabledProtocols(new String[]{RelayTls.PROTOCOL});
            s.connect(new InetSocketAddress(host,port),timeoutMs);s.setSoTimeout(timeoutMs);s.startHandshake();
            DataInputStream in=new DataInputStream(new BufferedInputStream(s.getInputStream()));
            DataOutputStream out=new DataOutputStream(new BufferedOutputStream(s.getOutputStream()));
            Frame c=read(in,MAX_PREAUTH_FRAME);
            if(c.type!=CHALLENGE)throw new IOException("Not an Enigma relay");
            In ci=new In(c.body);
            if(!VERSION.equals(new String(ci.fixed(4),StandardCharsets.US_ASCII)))throw new IOException("Unsupported relay version");
            byte[] nonce=ci.fixed(NONCE);ci.end();
            Frame h=hello.make(nonce);write(out,h.type,h.body);
            Frame w=expect(in,WELCOME,MAX_PREAUTH_FRAME);In wi=new In(w.body);int role=wi.u8();byte[] box=wi.fixed(ID);wi.end();
            return new RelayClient(s,in,out,role,box);
        }catch(Exception e){try{s.close();}catch(IOException ignored){}throw e;}
    }
    private static Frame expect(DataInputStream in,int type,int max)throws IOException{
        Frame f=read(in,Math.max(max,MAX_PREAUTH_FRAME)); // room for an ERROR frame
        if(f.type==ERROR){In e=new In(f.body);int code=e.u8();throw new RelayException(code,new String(e.rest(),StandardCharsets.UTF_8));}
        if(f.type!=type)throw new IOException("Unexpected reply from relay");
        return f;
    }

    public void put(byte[] id,List<byte[]> mailboxes,byte[] blob)throws IOException{
        Out o=new Out().fixed(id,ID).u16(mailboxes.size());for(byte[] m:mailboxes)o.fixed(m,ID);
        byte[] head=o.bytes();
        out.writeByte(PUT);out.writeInt(head.length+blob.length);out.write(head);out.write(blob);out.flush();
        if(!Arrays.equals(expect(in,ACCEPTED,ID).body,id))throw new IOException("Relay confirmed a different package");
    }
    public static final class Listed{public final byte[] id;public final int size;Listed(byte[] id,int size){this.id=id;this.size=size;}}
    public List<Listed> list()throws IOException{
        write(out,LIST,new byte[0]);In i=new In(expect(in,ITEMS,4+20*100000).body);int n=i.u32();
        if(n<0||n>100000)throw new IOException("Bad list");
        List<Listed> l=new ArrayList<>(n);for(int k=0;k<n;k++)l.add(new Listed(i.fixed(ID),i.u32()));i.end();return l;
    }
    public byte[] get(byte[] id)throws IOException{
        write(out,GET,id);In i=new In(expect(in,ITEM,MAX_PACKAGE+ID).body);
        if(!Arrays.equals(i.fixed(ID),id))throw new IOException("Relay returned a different package");
        return i.rest();
    }
    public void done(byte[] id)throws IOException{write(out,DONE,id);expect(in,OK,ID);}
    public void access(AccessList list)throws IOException{write(out,ACCESS,list.encode());expect(in,OK,0);}

    @Override public void close()throws IOException{socket.close();}
}
