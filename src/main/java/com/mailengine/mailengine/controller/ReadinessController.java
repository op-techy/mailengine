package com.mailengine.mailengine.controller;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class ReadinessController {

    @GetMapping("/ready")
    public String ready() {
        return "OK";
    }
}