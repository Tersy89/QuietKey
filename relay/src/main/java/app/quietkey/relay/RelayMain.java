package app.quietkey.relay;

import com.google.zxing.BarcodeFormat;
import com.google.zxing.EncodeHintType;
import com.google.zxing.common.BitMatrix;
import com.google.zxing.qrcode.QRCodeWriter;
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel;
import java.awt.image.BufferedImage;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import javax.imageio.ImageIO;
import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.security.KeyStore;
import java.util.EnumMap;
import java.util.Map;

/**
 * Runs a relay: java -jar enigma-relay.jar [--port 8443] [--state DIR] [--bind ADDRESS]
 * [--public-host NAME (default: this computer's local network address)] [--new-code] [--hold-days 7] [--max-memory-mb 1024], or --show-join to print
 * the join QR of a relay that is already running. While it runs, typing join, qr (also opens the picture), new-code,
 * status or help in its window shows the join QR again, changes the code, or shows counts. Each start
 * and code change also writes join-link.txt and join-qr.png into the state folder.
 */
public final class RelayMain {
    private RelayMain(){}
    static final String LINK_FILE="join-link.txt",PNG_FILE="join-qr.png";

    public static void main(String[] args)throws Exception{
        // Write in the console's own character set (Windows consoles are often code page 437 or 850,
        // which have the block characters), or the QR prints as garbage.
        java.nio.charset.Charset cs=System.console()!=null?System.console().charset():StandardCharsets.UTF_8;
        if(!cs.newEncoder().canEncode("█▄▀"))cs=StandardCharsets.UTF_8;
        PrintStream out=new PrintStream(System.out,true,cs);
        int port=8443;String host=null,bind="0.0.0.0";Path state=Paths.get("enigma-relay-state");boolean newCode=false,showJoin=false;long maxMb=1024,holdDays=7;
        for(int i=0;i<args.length;i++){
            switch(args[i]){
                case "--port":port=Integer.parseInt(args[++i]);break;
                case "--state":state=Paths.get(args[++i]);break;
                case "--bind":bind=args[++i];break;
                case "--public-host":host=args[++i];break;
                case "--new-code":case "--new-setup":newCode=true;break;
                case "--hold-days":holdDays=Long.parseLong(args[++i]);break;
                case "--max-memory-mb":maxMb=Long.parseLong(args[++i]);break;
                case "--show-join":showJoin=true;break;
                case "--help":case "-h":usage(out);return;
                default:out.println("Unknown option: "+args[i]);usage(out);System.exit(2);
            }
        }
        if(showJoin){
            Path f=state.resolve(LINK_FILE);
            if(!Files.exists(f)){out.println("No join link in "+state.toAbsolutePath()+". Start the relay first (same --state).");System.exit(1);}
            String link=Files.readString(f,StandardCharsets.UTF_8).trim();
            if(!link.startsWith("enigma-relay:")){out.println("Damaged "+f);System.exit(1);}
            printJoin(out,link,state);return;
        }
        boolean detected=false;
        if(host==null&&!"127.0.0.1".equals(bind)){host=localAddress();detected=host!=null;}
        RelayTls.ensureDirectory(state);
        KeyStore ks=RelayTls.loadOrCreate(state.resolve("relay-tls.p12"));
        byte[] pin=RelayTls.pin(ks);
        RelayCore core=new RelayCore(state.resolve("relay-state.properties"),System::currentTimeMillis,
                Math.min(RelayCore.DEFAULT_MAILBOX_QUOTA,maxMb*1024*1024),maxMb*1024*1024,holdDays*24L*60*60*1000);
        if(newCode)core.newAccessCode();
        RelayServer server=new RelayServer(core,RelayTls.server(ks),pin,InetAddress.getByName(bind),port);
        server.start();

        String link=writeJoin(state,host,server.port(),pin,core.accessCode());
        out.println("Enigma relay ("+RelayWire.VERSION+") listening on "+bind+":"+server.port());
        out.println("Relay key pin: "+RelayWire.b64(pin));
        out.println("Messages are end-to-end encrypted: this relay can't read them. They are held in memory only");
        out.println("and deleted once collected or after "+holdDays+" days. Nothing is logged.");
        printJoin(out,link,state);
        if(detected){
            out.println("Address "+host+" found on this computer's network. Only phones on the same Wi-Fi can use this join link.");
            out.println("Phones away from home: on your router forward TCP port "+server.port()+" to "+host+", then start again with --public-host <your public IP or name>.");
        }
        else if(host==null)out.println("No address in the join link: start with --public-host <this computer's address>.");
        out.println(COMMANDS);
        Runtime.getRuntime().addShutdownHook(new Thread(server::close));
        final String h=host;final int p=server.port();final Path st=state;
        commands(System.in,out,core,st,()->writeJoin(st,h,p,pin,core.accessCode()),holdDays);
        Thread.currentThread().join(); // no console (a service): keep running
    }

    static final String COMMANDS="Type join to show the join link and QR again, qr to also open the QR as a picture,"+System.lineSeparator()+"new-code to shut out old links, status, or help.";

    interface LinkMaker{String make()throws Exception;}

    /** Reads typed commands until the console closes. */
    static void commands(InputStream in,PrintStream out,RelayCore core,Path state,LinkMaker link,long holdDays){
        try(BufferedReader r=new BufferedReader(new InputStreamReader(in,StandardCharsets.UTF_8))){
            for(String line;(line=r.readLine())!=null;){
                try{command(line.trim().toLowerCase(java.util.Locale.ROOT),out,core,state,link,holdDays);}
                catch(Exception e){out.println("Failed: "+e.getMessage());}
            }
        }catch(IOException closed){/* no console */}
    }
    static void command(String c,PrintStream out,RelayCore core,Path state,LinkMaker link,long holdDays)throws Exception{
        switch(c){
            case "":return;
            case "join":case "code":case "link":printJoin(out,link.make(),state);return;
            case "qr":printJoin(out,link.make(),state);openImage(out,state);return;
            case "new-code":
                core.newAccessCode();
                out.println("New access code. Old join links no longer connect; phones that used them must scan this:");
                printJoin(out,link.make(),state);return;
            case "status":
                out.println("Waiting: "+core.itemCount()+" package(s), "+(core.totalBytes()+1023)/1024+" KiB, "+core.mailboxCount()+" mailbox(es). Hold time "+holdDays+" days.");return;
            case "help":case "?":out.println(COMMANDS);out.println("Ctrl+C stops the relay.");return;
            default:out.println("Unknown command: "+c+". "+COMMANDS);
        }
    }

    static void printJoin(PrintStream out,String link,Path state)throws Exception{
        out.println();
        out.println("Join QR. Any phone with it can use this relay: Enigma > Device > Relay server > Scan.");
        out.println("Share it only with people who may use this relay. To shut others out, type new-code.");
        out.println(qr(link));
        out.println(link);
        if(state!=null&&Files.exists(state.resolve(PNG_FILE)))out.println("The same QR as an image: "+state.resolve(PNG_FILE).toAbsolutePath().normalize());
        out.println();
    }

    /** This computer's address on its local network (192.168.x, 10.x or 172.16-31.x), or null. */
    static String localAddress(){
        try{
            String any=null;
            for(java.net.NetworkInterface ni:java.util.Collections.list(java.net.NetworkInterface.getNetworkInterfaces())){
                if(!ni.isUp()||ni.isLoopback()||ni.isVirtual()||ni.isPointToPoint())continue;
                String n=ni.getName().toLowerCase(java.util.Locale.ROOT)+" "+String.valueOf(ni.getDisplayName()).toLowerCase(java.util.Locale.ROOT);
                if(n.contains("docker")||n.contains("vmnet")||n.contains("virtualbox")||n.contains("hyper-v")||n.contains("wsl")||n.contains("utun")||n.contains("bridge"))continue;
                for(InetAddress a:java.util.Collections.list(ni.getInetAddresses())){
                    if(!(a instanceof java.net.Inet4Address)||!a.isSiteLocalAddress())continue;
                    if(a.getHostAddress().startsWith("192.168."))return a.getHostAddress();
                    if(any==null)any=a.getHostAddress();
                }
            }
            return any;
        }catch(Exception e){return null;}
    }

    /** Opens join-qr.png in the computer's picture viewer, where there is a desktop. */
    static void openImage(PrintStream out,Path state){
        Path png=state.resolve(PNG_FILE);
        try{
            if(!java.awt.GraphicsEnvironment.isHeadless()&&java.awt.Desktop.isDesktopSupported()&&Files.exists(png))java.awt.Desktop.getDesktop().open(png.toFile());
        }catch(Exception e){out.println("Couldn't open the image; open "+png.toAbsolutePath().normalize()+" yourself.");}
    }

    /** Makes the join link and saves it, with a QR image, beside the relay's state. */
    static String writeJoin(Path state,String host,int port,byte[] pin,byte[] code)throws Exception{
        String link=RelayWire.joinLink(host,port,pin,code);
        Path tmp=state.resolve(LINK_FILE+".tmp");
        Files.writeString(tmp,link+"\n",StandardCharsets.UTF_8);
        Files.move(tmp,state.resolve(LINK_FILE),StandardCopyOption.REPLACE_EXISTING,StandardCopyOption.ATOMIC_MOVE);
        Path png=state.resolve(PNG_FILE+".tmp");
        ImageIO.write(qrImage(link,8),"png",png.toFile());
        Files.move(png,state.resolve(PNG_FILE),StandardCopyOption.REPLACE_EXISTING,StandardCopyOption.ATOMIC_MOVE);
        return link;
    }

    private static BitMatrix matrix(String text)throws Exception{
        Map<EncodeHintType,Object> hints=new EnumMap<>(EncodeHintType.class);
        hints.put(EncodeHintType.ERROR_CORRECTION,ErrorCorrectionLevel.M);hints.put(EncodeHintType.MARGIN,2);
        return new QRCodeWriter().encode(text,BarcodeFormat.QR_CODE,0,0,hints);
    }
    /** Black on white, scale pixels per module. */
    static BufferedImage qrImage(String text,int scale)throws Exception{
        BitMatrix m=matrix(text);
        BufferedImage img=new BufferedImage(m.getWidth()*scale,m.getHeight()*scale,BufferedImage.TYPE_BYTE_BINARY);
        for(int y=0;y<img.getHeight();y++)for(int x=0;x<img.getWidth();x++)img.setRGB(x,y,m.get(x/scale,y/scale)?0xFF000000:0xFFFFFFFF);
        return img;
    }

    private static void usage(PrintStream out){
        out.println("java -jar enigma-relay.jar [--port 8443] [--state enigma-relay-state] [--bind 0.0.0.0]");
        out.println("    [--public-host relay.example.org] [--new-code] [--hold-days 7] [--max-memory-mb 1024]");
        out.println("java -jar enigma-relay.jar --show-join [--state enigma-relay-state]   (join QR of a running relay)");
        out.println(COMMANDS);
    }

    /** Renders a QR code with half-block characters, two modules per text row. */
    static String qr(String text)throws Exception{
        BitMatrix m=matrix(text);
        StringBuilder sb=new StringBuilder();
        for(int y=0;y<m.getHeight();y+=2){
            for(int x=0;x<m.getWidth();x++){
                boolean top=m.get(x,y),bottom=y+1<m.getHeight()&&m.get(x,y+1);
                // Light-on-dark terminals: draw the light modules so the code scans either way round.
                sb.append(top&&bottom?' ':top?'▄':bottom?'▀':'█');
            }
            sb.append('\n');
        }
        return sb.toString();
    }
}
