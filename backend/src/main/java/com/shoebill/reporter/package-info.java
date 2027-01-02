@org.springframework.modulith.ApplicationModule(
        allowedDependencies = {
                "common",
                "ratelimiter :: api", "ratelimiter :: dto",
                "supplier :: api", "supplier :: dto",
                "resourcegroup :: api", "resourcegroup :: dto",
                "consumption :: api", "consumption :: dto",
                "settings :: api", "settings :: dto"
        }
)
package com.shoebill.reporter;
