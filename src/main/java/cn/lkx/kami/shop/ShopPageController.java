package cn.lkx.kami.shop;

import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;

@Controller
public class ShopPageController {
    @GetMapping({"/payment", "/payment/"})
    public String page() {
        return "forward:/payment/index.html";
    }
}
