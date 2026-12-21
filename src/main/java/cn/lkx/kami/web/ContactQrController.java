package cn.lkx.kami.web;

import cn.lkx.kami.support.BizException;
import java.io.*;
import java.util.Base64;
import javax.imageio.ImageIO;
import javax.imageio.stream.MemoryCacheImageInputStream;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.*;

@RestController
public class ContactQrController {
    private final JdbcTemplate jdbc;

    public ContactQrController(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @GetMapping(value="/api/contact/wechat", produces=MediaType.IMAGE_PNG_VALUE)
    public ResponseEntity<byte[]> current() throws IOException {
        var images = jdbc.query("SELECT image_png FROM contact_qr WHERE id=1",
                (rs, row) -> rs.getBytes(1));
        byte[] png = images.isEmpty()
                ? new ClassPathResource("static/images/wechat.png").getContentAsByteArray()
                : images.get(0);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(png);
    }

    static byte[] normalize(String image) {
        if (image == null || image.isBlank() || image.length() > 1398104)
            throw new BizException(400, "请选择不超过 1 MB 的图片");
        try {
            byte[] bytes = Base64.getDecoder().decode(image);
            if (bytes.length > 1048576) throw new BizException(400, "图片不能超过 1 MB");
            try (var input = new MemoryCacheImageInputStream(new ByteArrayInputStream(bytes))) {
                var readers = ImageIO.getImageReaders(input);
                if (!readers.hasNext()) throw new IOException();
                var reader = readers.next();
                try {
                    String format = reader.getFormatName();
                    if (!format.equalsIgnoreCase("PNG") && !format.equalsIgnoreCase("JPEG"))
                        throw new IOException();
                    reader.setInput(input);
                    if (reader.getWidth(0) > 2048 || reader.getHeight(0) > 2048)
                        throw new BizException(400, "图片宽高不能超过 2048 像素");
                    var output = new ByteArrayOutputStream();
                    ImageIO.write(reader.read(0), "png", output);
                    return output.toByteArray();
                } finally {
                    reader.dispose();
                }
            }
        } catch (IOException | IllegalArgumentException ex) {
            throw new BizException(400, "请上传有效的 PNG 或 JPG 图片");
        }
    }
}
