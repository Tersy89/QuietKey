package app.quietkey.relay;

import static org.junit.Assert.*;

import com.google.zxing.BinaryBitmap;
import com.google.zxing.RGBLuminanceSource;
import com.google.zxing.common.HybridBinarizer;
import com.google.zxing.qrcode.QRCodeReader;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import javax.imageio.ImageIO;
import org.junit.*;
import org.junit.rules.TemporaryFolder;

/** Showing the join QR and link on demand: saved files, typed commands and a new access code. */
public final class RelayMainTest {
    @Rule public TemporaryFolder tmp=new TemporaryFolder();
    Path state;RelayCore core;byte[] pin;ByteArrayOutputStream text;PrintStream out;

    @Before public void setup()throws Exception{
        state=tmp.newFolder("state").toPath();
        core=new RelayCore(state.resolve("relay-state.properties"),System::currentTimeMillis,1<<20,1<<22,86_400_000L);
        pin=RelayTls.pin(RelayTls.create());text=new ByteArrayOutputStream();out=new PrintStream(text,true,StandardCharsets.UTF_8);
    }
    private String link()throws Exception{return RelayMain.writeJoin(state,"192.168.1.20",8443,pin,core.accessCode());}
    private static String decode(Path png)throws Exception{
        BufferedImage img=ImageIO.read(png.toFile());int w=img.getWidth(),h=img.getHeight();
        return new QRCodeReader().decode(new BinaryBitmap(new HybridBinarizer(new RGBLuminanceSource(w,h,img.getRGB(0,0,w,h,null,0,w))))).getText();
    }

    @Test public void theJoinLinkAndAScannableQrImageAreSaved()throws Exception{
        String link=link();
        assertEquals(RelayWire.joinLink("192.168.1.20",8443,pin,core.accessCode()),link);
        assertEquals(link,Files.readString(state.resolve(RelayMain.LINK_FILE),StandardCharsets.UTF_8).trim());
        assertEquals("the image scans to the same link",link,decode(state.resolve(RelayMain.PNG_FILE)));
    }
    @Test public void typedCommandsShowTheJoinQrAndChangeTheCode()throws Exception{
        String first=link();
        RelayMain.commands(new ByteArrayInputStream("join\nstatus\nnew-code\nwhat\n".getBytes(StandardCharsets.UTF_8)),out,core,state,this::link,7);
        String shown=text.toString(StandardCharsets.UTF_8);
        assertTrue(shown.contains(first));
        assertTrue(shown.contains("Waiting: 0 package(s)"));
        assertTrue(shown.contains("Old join links no longer connect"));
        assertTrue(shown.contains("Unknown command: what"));
        String second=Files.readString(state.resolve(RelayMain.LINK_FILE),StandardCharsets.UTF_8).trim();
        assertNotEquals("new-code gives a new link",first,second);
        assertTrue("and shows it",shown.contains(second));
        assertEquals(second,decode(state.resolve(RelayMain.PNG_FILE)));
        RelayCore reloaded=new RelayCore(state.resolve("relay-state.properties"),System::currentTimeMillis,1<<20,1<<22,86_400_000L);
        assertArrayEquals("the new code is kept after a restart",core.accessCode(),reloaded.accessCode());
    }
    @Test public void theStateFolderIsOwnerOnlyOnMacAndLinux()throws Exception{
        Path dir=tmp.getRoot().toPath().resolve("fresh");
        RelayTls.ensureDirectory(dir);
        Assume.assumeTrue("POSIX permissions (macOS, Linux)",Files.getFileStore(dir).supportsFileAttributeView(java.nio.file.attribute.PosixFileAttributeView.class));
        assertEquals("rwx------",java.nio.file.attribute.PosixFilePermissions.toString(Files.getPosixFilePermissions(dir)));
    }
}
