package com.shoebill.supplier.api;

import java.util.List;
import java.util.Optional;
import com.shoebill.supplier.dto.ProviderAccountSummary;
import com.shoebill.supplier.dto.SupplierModelView;
import com.shoebill.supplier.dto.SupplierPricing;

/**
 * 供应商模型目录与账号概览只读查询契约（模块依赖方向：inference 等外部模块 -> supplier）。
 * <p>
 * 提供供应商模型编码、平台模型编码与模型 ID 之间的映射查询、定价查询及账号摘要列表；
 * 底层目录支持运行时重载（{@link #reloadNow()}）以刷新缓存视图。
 */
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
