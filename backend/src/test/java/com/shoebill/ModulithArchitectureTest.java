package com.shoebill;

import com.shoebill.common.config.ShoebillProperties;
import com.shoebill.ratelimiter.api.RateLimiterFacade;
import java.io.IOException;
import java.lang.annotation.Annotation;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.springframework.modulith.core.ApplicationModule;
import org.springframework.modulith.core.ApplicationModules;
import org.springframework.validation.annotation.Validated;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ModulithArchitectureTest {

    @Test
    void verifyModulithBoundaries() {
        ApplicationModules modules = ApplicationModules.of(ShoebillApplication.class);
        modules.verify();

        Set<String> moduleNames = modules.stream()
                .map(ApplicationModule::getName)
                .collect(Collectors.toSet());
        assertFalse(moduleNames.contains("gateway"), "Legacy gateway module must be removed");
        assertEquals(Set.of(
                "common",
                "ratelimiter",
                "mockupstream",
                "settings",
                "supplier",
                "resourcegroup",
                "consumption",
                "identity",
                "reporter",
                "inference"
        ), moduleNames);
    }

    @Test
    void verifyRatelimiterHasZeroServletDependencies() throws Exception {
        Path classesRoot = Path.of(
                RateLimiterFacade.class.getProtectionDomain().getCodeSource().getLocation().toURI()
        );
        Path ratelimiterDir = classesRoot.resolve("com/shoebill/ratelimiter");
        assertTrue(Files.isDirectory(ratelimiterDir), "ratelimiter classes directory must exist");

        try (Stream<Path> walk = Files.walk(ratelimiterDir)) {
            List<Path> classFiles = walk.filter(p -> p.toString().endsWith(".class")).toList();
            assertFalse(classFiles.isEmpty(), "ratelimiter must contain compiled class files");
            for (Path cf : classFiles) {
                byte[] bytes = Files.readAllBytes(cf);
                String latin1 = new String(bytes, StandardCharsets.ISO_8859_1);
                assertFalse(
                        latin1.contains("jakarta/servlet") || latin1.contains("org/springframework/web/servlet"),
                        () -> "Forbidden servlet reference found in " + cf
                );
            }
        }
    }

    @Test
    void verifyPropertiesContainZeroBeanValidationAnnotations() throws IOException {
        List<Class<?>> targets = List.of(
                ShoebillProperties.class,
                ShoebillProperties.Instance.class,
                ShoebillProperties.Security.class,
                ShoebillProperties.Redis.class,
                ShoebillProperties.Pubsub.class,
                ShoebillProperties.Ratelimiter.class,
                ShoebillProperties.Routing.class,
                ShoebillProperties.Supplier.class,
                ShoebillProperties.Events.class,
                ShoebillProperties.Upstream.class,
                ShoebillProperties.Scheduler.class,
                ShoebillProperties.RecordWriter.class,
                ShoebillProperties.Rocketmq.class,
                ShoebillProperties.Oauth.class,
                ShoebillProperties.Oauth.Chatgpt.class,
                ShoebillProperties.Grafana.class
        );
        for (Class<?> clazz : targets) {
            for (Annotation ann : clazz.getAnnotations()) {
                assertFalse(isValidationAnnotation(ann), "Forbidden annotation on " + clazz.getName());
            }
            for (var rc : clazz.getRecordComponents()) {
                for (Annotation ann : rc.getAnnotations()) {
                    assertFalse(isValidationAnnotation(ann), "Forbidden annotation on component " + rc.getName());
                }
            }
        }
    }

    private static boolean isValidationAnnotation(Annotation ann) {
        Class<? extends Annotation> type = ann.annotationType();
        String name = type.getName();
        return type.equals(Validated.class)
                || name.startsWith("jakarta.validation.")
                || name.startsWith("javax.validation.");
    }
}
