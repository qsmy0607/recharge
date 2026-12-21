package cn.lkx.kami.web;

import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;

@Controller
public class SmsPageController {
    @GetMapping("/sms")
    public String page() {
        return "forward:/sms/index.html";
    }

    @GetMapping({"/sms.html", "/sms/"})
    public String redirectToSms() {
        return "redirect:/sms";
    }
}
