package com.taskrelay.api;

import io.swagger.v3.oas.annotations.Hidden;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;

/**
 * The bare URL shows the dashboard (static/index.html). The page itself is public; the data it
 * loads comes from /api/**, which still needs the X-API-Key header.
 */
@Hidden
@Controller
public class HomeController {

    @GetMapping("/")
    public String home() {
        return "forward:/index.html";
    }
}
