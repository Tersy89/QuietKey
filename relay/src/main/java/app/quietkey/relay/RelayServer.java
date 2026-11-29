package app.quietkey.relay;

import static app.quietkey.relay.RelayWire.*;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.Closeable;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.net.InetAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLServerSocket;

/**
 * Accepts pinned TLS 1.3 connections and speaks ERL1 for each one. It keeps no per-connection
 * log: addresses, timing and sizes pass through memory only.
 */
public final class RelayServer implements Closeable {
    public static final int MAX_CONNECTIONS=128,AUTH_TIMEOUT_MS=15000,IDLE_TIMEOUT_MS=5*60*1000;
    private final RelayCore core;private final byte[] pin;private final SSLServerSocket server;
    private final ExecutorService pool=new ThreadPoolExecutor(0,MAX_CONNECTIONS,30,TimeUnit.SECONDS,new SynchronousQueue<>());
    private final ScheduledExecutorService sweeper=Executors.newSingleThreadScheduledExecutor();
    private volatile boolean closed;

    public RelayServer(RelayCore core,SSLContext tls,byte[] pin,InetAddress bind,int port)throws IOException{
        this.core=core;this.pin=pin.clone();
        server=(SSLServerSocket)tls.getServerSocketFactory().createServerSocket(port,64,bind);
        server.setEnabledProtocols(new String[]{RelayTls.PROTOCOL});
    }
    public int port(){return server.getLocalPort();}

    public void start(){
        sweeper.scheduleAtFixedRate(core::sweep,1,1,TimeUnit.MINUTES);
        Thread t=new Thread(this::acceptLoop,"relay-accept");t.setDaemon(true);t.start();
    }
    private void acceptLoop(){
        while(!closed){
            Socket s;
            try{s=server.accept();}catch(IOException e){if(closed)return;continue;}
            try{pool.execute(()->serve(s));}catch(RejectedExecutionException e){quietClose(s);}
        }
    }

    private void serve(Socket socket){
        try(Socket s=socket){
            s.setSoTimeout(AUTH_TIMEOUT_MS);
            DataInputStream in=new DataInputStream(new BufferedInputStream(s.getInputStream()));
            DataOutputStream out=new DataOutputStream(new BufferedOutputStream(s.getOutputStream()));
            byte[] nonce=random(NONCE);
            write(out,CHALLENGE,new Out().raw(VERSION.getBytes(StandardCharsets.US_ASCII)).fixed(nonce,NONCE).bytes());
            RelayCore.Session session;
            try{session=admit(read(in,MAX_PREAUTH_FRAME),nonce);}
            catch(RelayException e){error(out,e);return;}
            int role=core.role(session);
            write(out,WELCOME,new Out().u8(role).fixed(session.mailbox,ID).bytes());
            s.setSoTimeout(IDLE_TIMEOUT_MS);
            while(!closed){
                Frame f;
                try{f=read(in,core.role(session)==ROLE_LIMITED?MAX_LIMITED_FRAME:MAX_FRAME);}
                catch(RelayException e){error(out,e);return;} // Oversized: the stream can't be resynchronised.
                try{handle(session,f,out);}
                catch(RelayException e){error(out,e);if(core.role(session)<0)return;} // removed from the group: disconnect
            }
        }catch(IOException|RuntimeException e){
            // Disconnects, timeouts and TLS failures (including a phone refusing our pin) end the connection quietly.
        }
    }

    private RelayCore.Session admit(Frame f,byte[] nonce)throws IOException{
        In in=new In(f.body);
        if(f.type==AUTH){
            byte[] group=in.fixed(ID),pub=in.fixed(KEY);int hasToken=in.u8();
            if(hasToken>1)throw new RelayException(E_BAD_REQUEST,"Bad token flag");
            byte[] token=hasToken==1?in.fixed(TOKEN):null;byte[] sig=in.fixed(SIG);in.end();
            return core.authenticate(group,pub,token,nonce,pin,sig);
        }
        if(f.type==CLAIM){
            byte[] group=in.fixed(ID),admin=in.fixed(KEY),code=in.fixed(CODE),sig=in.fixed(SIG);in.end();
            return core.claim(group,admin,code,nonce,pin,sig);
        }
        throw new RelayException(E_BAD_REQUEST,"Authenticate first");
    }

    private void handle(RelayCore.Session s,Frame f,DataOutputStream out)throws IOException{
        In in=new In(f.body);
        switch(f.type){
            case PUT:{
                byte[] id=in.fixed(ID);int n=in.u16();
                if(n==0||n>MAX_RECIPIENTS)throw new RelayException(E_BAD_REQUEST,"Bad recipient count");
                List<byte[]> boxes=new ArrayList<>(n);for(int i=0;i<n;i++)boxes.add(in.fixed(ID));
                core.put(s,id,boxes,in.rest());
                write(out,ACCEPTED,id);return;
            }
            case LIST:{
                in.end();List<RelayCore.Listed> l=core.list(s);Out o=new Out().u32(l.size());
                for(RelayCore.Listed i:l)o.fixed(i.id,ID).u32(i.size);
                write(out,ITEMS,o.bytes());return;
            }
            case GET:{
                byte[] id=in.fixed(ID);in.end();byte[] blob=core.get(s,id);
                out.writeByte(ITEM);out.writeInt(ID+blob.length);out.write(id);out.write(blob);out.flush();return;
            }
            case DONE:{byte[] id=in.fixed(ID);in.end();core.done(s,id);write(out,OK,id);return;}
            case ACCESS:{core.access(s,f.body);write(out,OK,new byte[0]);return;}
            default:throw new RelayException(E_BAD_REQUEST,"Unknown frame type");
        }
    }

    private static void error(DataOutputStream out,RelayException e){
        try{String m=e.getMessage()==null?"":e.getMessage();write(out,ERROR,new Out().u8(e.code).raw(m.getBytes(StandardCharsets.UTF_8)).bytes());}
        catch(IOException ignored){}
    }
    private static void quietClose(Socket s){try{s.close();}catch(IOException ignored){}}

    @Override public void close(){
        closed=true;sweeper.shutdownNow();pool.shutdownNow();
        try{server.close();}catch(IOException ignored){}
    }
}
