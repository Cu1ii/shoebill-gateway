package com.shoebill.supplier.internal.extension;

import com.alibaba.cola.extension.ExtensionAutoConfiguration;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;

/**
 * 显式导入 COLA ExtensionAutoConfiguration：cola-component-extension-starter 5.0.0
 * 仅提供 META-INF/spring.factories，未提供 Spring Boot 3 AutoConfiguration.imports。
 */
@Configuration
@Import(ExtensionAutoConfiguration.class)
public class SupplierExtensionConfig {
}
