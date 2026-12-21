package cn.lkx.kami.web;

import cn.lkx.kami.support.BizException;
import java.nio.file.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.mock.web.MockHttpServletRequest;
import static org.junit.jupiter.api.Assertions.*;

class ContactQrTest {
    @Test void uploadReplaceAndReset() throws Exception {
        var db = new JdbcTemplate(new DriverManagerDataSource("jdbc:h2:mem:contact;MODE=MySQL;DB_CLOSE_DELAY=-1"));
        db.execute(Files.readString(Path.of("migrations/028-contact-qr.sql")));
        var admin = new ConsoleController("admin","",null,null,null,db);
        var page = new ContactQrController(db);
        byte[] original = page.current().getBody();
        var request = new MockHttpServletRequest("POST","/api/console/contact-qr");
        var bad = new ConsoleController.ContactUpload("YWJj");
        assertEquals(401,assertThrows(BizException.class,()->admin.saveContactQr(request,bad)).getStatus());
        request.getSession().setAttribute("console","token");
        assertEquals(403,assertThrows(BizException.class,()->admin.resetContactQr(request)).getStatus());
        request.addHeader("X-CSRF-Token","token");
        assertEquals(400,assertThrows(BizException.class,()->admin.saveContactQr(request,bad)).getStatus());
        for(int n : new int[]{120,320}){
            var image = new java.awt.image.BufferedImage(n,n,java.awt.image.BufferedImage.TYPE_INT_RGB);
            var output = new java.io.ByteArrayOutputStream();
            javax.imageio.ImageIO.write(image,"jpg",output);
            admin.saveContactQr(request,new ConsoleController.ContactUpload(Base64.getEncoder().encodeToString(output.toByteArray())));
            assertEquals(n,javax.imageio.ImageIO.read(new java.io.ByteArrayInputStream(page.current().getBody())).getWidth());
        }
        admin.resetContactQr(request);
        assertArrayEquals(original,page.current().getBody());
    }
}
