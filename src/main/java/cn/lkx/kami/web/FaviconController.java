package cn.lkx.kami.web;

import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.servlet.view.RedirectView;

@Controller
public class FaviconController {
    @GetMapping("/favicon.ico")
    public RedirectView favicon() {
        return new RedirectView("/favicon.svg", true);
    }
}
