package cn.edu.group2.academic;

import java.io.*;
import java.util.*;
import java.util.concurrent.Semaphore;
import javax.imageio.ImageIO;
import jakarta.servlet.http.*;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.rendering.PDFRenderer;
import org.springframework.web.bind.annotation.*;

@RestController
class PdfReadingController {
    private final ResearchFileController files;
    private final Semaphore renderers=new Semaphore(2);
    PdfReadingController(ResearchFileController files){this.files=files;}

    @GetMapping("/api/research-files/{id}/pages/{page}")
    Object page(@PathVariable String id,@PathVariable int page,HttpServletRequest req,HttpServletResponse res){
        res.setHeader("Cache-Control","private, no-store");
        if(page<1||page>250)throw ApiException.bad("无效页码");
        if(!renderers.tryAcquire())throw new ApiException(429,"PDF_BUSY","页面转换繁忙，请稍后重试");
        try(var pdf=Loader.loadPDF(files.pageBytes(req,id))){
            if(page>pdf.getNumberOfPages())throw ApiException.bad("页码超出范围");
            var bounds=pdf.getPage(page-1).getCropBox();
            float edge=Math.max(bounds.getWidth(),bounds.getHeight());
            if(!Float.isFinite(edge)||Math.min(bounds.getWidth(),bounds.getHeight())<1)
                throw ApiException.bad("无法显示此页");
            var renderer=new PDFRenderer(pdf);
            renderer.setSubsamplingAllowed(true);
            var image=renderer.renderImage(page-1,Math.min(2,1440f/edge));
            var bytes=new ByteArrayOutputStream();
            ImageIO.write(image,"png",bytes);
            // Membership or file status may have changed while rendering.
            var result=new LinkedHashMap<>(files.annotations(req,id,page));
            result.put("page",page);
            result.put("pages",pdf.getNumberOfPages());
            result.put("png",Base64.getEncoder().encodeToString(bytes.toByteArray()));
            return result;
        }catch(IOException|IllegalArgumentException ex){
            throw ApiException.bad("此页无法预览，可下载后阅读");
        }finally{renderers.release();}
    }
}
