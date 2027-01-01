package com.shoebill.identity;

import java.util.Optional;

public interface IdentityApi {

    Optional<AuthenticatedPrincipal> authenticateGatewayKey(String plainKey);

    Optional<UserIdentityView> findUserById(long userId);

    void touchKeyLastUsed(long apiKeyId);

    void reloadNow();
}
