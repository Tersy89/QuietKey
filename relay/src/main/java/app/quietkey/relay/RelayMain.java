package app.quietkey.relay;

import com.google.zxing.BarcodeFormat;
import com.google.zxing.EncodeHintType;
import com.google.zxing.common.BitMatrix;
import com.google.zxing.qrcode.QRCodeWriter;
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel;
import java.io.PrintStream;
import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.security.KeyStore;
import java.util.EnumMap;
import java.util.Map;

/**
 * Runs a relay: java -jar enigma-relay.jar [--port 8443] [--state DIR] [--bind ADDRESS]
 * [--public-host NAME] [--new-code] [--hold-days 7] [--max-memory-mb 1024].
 */
public final class RelayMain {
    private RelayMain(){}

    public static void main(String[] args)throws Exception{
        PrintStream out=new PrintStream(System.out,true,StandardCharsets.UTF_8);
        int port=8443;String host=null,bind="0.0.0.0";Path state=Paths.get("enigma-relay-state");boolean newCode=false;long maxMb=1024,holdDays=7;
        for(int i=0;i<args.length;i++){
            switch(args[i]){
                case "--port":port=Integer.parseInt(args[++i]);break;
                case "--state":state=Paths.get(args[++i]);break;
                case "--bind":bind=args[++i];break;
                case "--public-host":host=args[++i];break;
                case "--new-code":case "--new-setup":newCode=true;break;
                case "--hold-days":holdDays=Long.parseLong(args[++i]);break;
                case "--max-memory-mb":maxMb=Long.parseLong(args[++i]);break;
                case "--help":case "-h":usage(out);return;
                default:out.println("Unknown option: "+args[i]);usage(out);System.exit(2);
            }
        }
        RelayTls.ensureDirectory(state);
        KeyStore ks=RelayTls.loadOrCreate(state.resolve("relay-tls.p12"));
        byte[] pin=RelayTls.pin(ks);
        RelayCore core=new RelayCore(state.resolve("relay-state.properties"),System::currentTimeMillis,
                Math.min(RelayCore.DEFAULT_MAILBOX_QUOTA,maxMb*1024*1024),maxMb*1024*1024,holdDays*24L*60*60*1000);
        if(newCode)core.newAccessCode();
        RelayServer server=new RelayServer(core,RelayTls.server(ks),pin,InetAddress.getByName(bind),port);
        server.start();

        String link=RelayWire.joinLink(host,server.port(),pin,core.accessCode());
        out.println("Enigma relay ("+RelayWire.VERSION+") listening on "+bind+":"+server.port());
        out.println("Relay key pin: "+RelayWire.b64(pin));
        out.println("Messages are end-to-end encrypted: this relay can't read them. They are held in memory only");
        out.println("and deleted once collected or after "+holdDays+" days. Nothing is logged.");
        out.println();
        out.println("Join QR. Any phone with it can use this relay: Enigma > Device > Relay server > Scan.");
        out.println("Share it only with people who may use this relay. To shut others out, restart with --new-code.");
        out.println(qr(link));
        out.println(link);
        if(host==null)out.println("No --public-host given: each phone types this relay's address.");
        Runtime.getRuntime().addShutdownHook(new Thread(server::close));
        Thread.currentThread().join();
    }

    private static void usage(PrintStream out){
        out.println("java -jar enigma-relay.jar [--port 8443] [--state enigma-relay-state] [--bind 0.0.0.0]");
        out.println("    [--public-host relay.example.org] [--new-code] [--hold-days 7] [--max-memory-mb 1024]");
    }

    /** Renders a QR code with half-block characters, two modules per text row. */
    static String qr(String text)throws Exception{
        Map<EncodeHintType,Object> hints=new EnumMap<>(EncodeHintType.class);
        hints.put(EncodeHintType.ERROR_CORRECTION,ErrorCorrectionLevel.M);hints.put(EncodeHintType.MARGIN,2);
        BitMatrix m=new QRCodeWriter().encode(text,BarcodeFormat.QR_CODE,0,0,hints);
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
