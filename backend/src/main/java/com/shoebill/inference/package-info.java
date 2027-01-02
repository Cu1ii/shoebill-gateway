@org.springframework.modulith.ApplicationModule(allowedDependencies = {
        "common",
        "identity :: api", "identity :: dto",
        "resourcegroup :: api", "resourcegroup :: dto",
        "supplier :: api", "supplier :: dto",
        "ratelimiter :: api", "ratelimiter :: dto",
        "consumption :: api", "consumption :: dto",
        "settings :: api", "settings :: dto",
        "reporter :: api", "reporter :: dto"
})
package com.shoebill.inference;
