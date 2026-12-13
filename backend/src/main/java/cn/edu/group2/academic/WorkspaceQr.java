package cn.edu.group2.academic;

import com.google.zxing.*;
import com.google.zxing.qrcode.QRCodeWriter;
import jakarta.servlet.http.HttpServletRequest;
import java.awt.image.BufferedImage;
import java.io.*;
import java.net.URI;
import java.util.Map;
import javax.imageio.ImageIO;
import org.springframework.core.env.Environment;
import org.springframework.web.bind.annotation.*;

@RestController
class WorkspaceQr {
    private final String origin;
    WorkspaceQr(Environment env) {this.origin=env.getProperty("APP_PUBLIC_ORIGIN","");}
    @PostMapping(value="/api/qr",consumes="text/plain",produces="image/png")
    byte[] privateImage(@RequestBody String url,HttpServletRequest request,jakarta.servlet.http.HttpServletResponse response) {
        response.setHeader("Cache-Control","private, no-store");
        return image(url,request);
    }
    @GetMapping(value="/api/qr",produces="image/png")
    byte[] image(@RequestParam String url,HttpServletRequest request) {
        try {
            URI target=URI.create(url).normalize();
            URI root=URI.create(origin.isBlank()?request.getRequestURL().toString():origin);
            if (!("https".equals(target.getScheme())||"http".equals(target.getScheme()))||
                !root.resolve("/").equals(target.resolve("/"))||target.getRawUserInfo()!=null||
                !target.getPath().startsWith("/api/web/")||target.getPath().contains("..")||
                target.getPath().contains("\\")||url.length()>1200) throw ApiException.bad("二维码仅支持站内页面");
            var code=new QRCodeWriter().encode(url,BarcodeFormat.QR_CODE,320,320,
                Map.of(EncodeHintType.CHARACTER_SET,"UTF-8",EncodeHintType.MARGIN,4));
            var image=new BufferedImage(320,320,BufferedImage.TYPE_BYTE_BINARY);
            for (int y=0;y<320;y++) for (int x=0;x<320;x++) image.setRGB(x,y,code.get(x,y)?0:0xffffff);
            var out=new ByteArrayOutputStream();
            ImageIO.write(image,"png",out);
            return out.toByteArray();
        } catch (WriterException|IOException|IllegalArgumentException ex) { throw ApiException.bad("无法生成二维码"); }
    }
}
