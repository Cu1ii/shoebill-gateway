package com.shoebill.supplier;

import java.util.List;
import java.util.Optional;

public interface SupplierCatalogApi {

    Optional<SupplierModelView> findBySupplierModelCode(String supplierModelCode);

    List<SupplierModelView> findByModelCode(String modelCode);

    Optional<SupplierModelView> findByModelId(long modelId);

    boolean existsModelCode(String requestedModel);

    List<SupplierModelView> listAllModels();

    Optional<SupplierPricing> getPricing(long modelId);

    List<ProviderAccountSummary> listAccountSummaries();

    void reloadNow();
}
