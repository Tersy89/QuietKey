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
 * A reference ERL2 client for the relay's own tests and tools (the app has its own in RelayLink).
 * It connects only to the relay whose TLS key matches the pin.
 */
public final class RelayClient implements Closeable {
    public final int mode;public final byte[] mailbox;
    private final SSLSocket socket;private final DataInputStream in;private final DataOutputStream out;private final int timeoutMs;

    private RelayClient(SSLSocket socket,DataInputStream in,DataOutputStream out,int mode,byte[] mailbox,int timeoutMs){
        this.socket=socket;this.in=in;this.out=out;this.mode=mode;this.mailbox=mailbox;this.timeoutMs=timeoutMs;
    }

    /** A send-only connection: shows the access code and nothing about who is sending. */
    public static RelayClient sender(String host,int port,byte[] pin,byte[] code,int timeoutMs)throws Exception{
        return open(host,port,pin,timeoutMs,nonce->new Out().fixed(code,CODE).u8(MODE_SEND).bytes());
    }
    /** Opens the mailbox of {@code identity}, proving the key with a signature over this connection's challenge. */
    public static RelayClient mailbox(String host,int port,byte[] pin,byte[] code,KeyPair identity,int timeoutMs)throws Exception{
        return open(host,port,pin,timeoutMs,nonce->new Out().fixed(code,CODE).u8(MODE_MAILBOX).fixed(identity.publicKey,KEY)
                .fixed(identity.sign(mailboxAuth(nonce,pin,identity.publicKey)),SIG).bytes());
    }
    private interface Hello{byte[] make(byte[] nonce);}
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
            write(out,HELLO,hello.make(nonce));
            Frame w=expect(in,WELCOME,MAX_PREAUTH_FRAME);In wi=new In(w.body);int mode=wi.u8();byte[] box=wi.fixed(ID);wi.end();
            return new RelayClient(s,in,out,mode,box,timeoutMs);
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
    /** Waits up to {@code seconds} for something in this mailbox, then lists it. */
    public List<Listed> await(int seconds)throws IOException{
        socket.setSoTimeout(timeoutMs+seconds*1000);
        try{
            write(out,WAIT,new Out().u16(seconds).bytes());In i=new In(expect(in,ITEMS,4+20*MAX_LISTED).body);int n=i.u32();
            if(n<0||n>MAX_LISTED)throw new IOException("Bad list");
            List<Listed> l=new ArrayList<>(n);for(int k=0;k<n;k++)l.add(new Listed(i.fixed(ID),i.u32()));i.end();return l;
        }finally{socket.setSoTimeout(timeoutMs);}
    }
    public List<Listed> list()throws IOException{return await(0);}
    public byte[] get(byte[] id)throws IOException{
        write(out,GET,id);In i=new In(expect(in,ITEM,MAX_PACKAGE+ID).body);
        if(!Arrays.equals(i.fixed(ID),id))throw new IOException("Relay returned a different package");
        return i.rest();
    }
    public void done(byte[] id)throws IOException{write(out,DONE,id);expect(in,OK,ID);}

    @Override public void close()throws IOException{socket.close();}
}
