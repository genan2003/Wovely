package com.wovely.products;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

@SpringBootApplication
@org.springframework.scheduling.annotation.EnableScheduling
public class WovelyProductsApplication {

	public static void main(String[] args) {
		SpringApplication.run(WovelyProductsApplication.class, args);
	}

}
