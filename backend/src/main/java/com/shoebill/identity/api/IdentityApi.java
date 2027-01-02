package com.shoebill.identity.api;

import java.util.Optional;
import com.shoebill.identity.dto.AuthenticatedPrincipal;
import com.shoebill.identity.dto.UserIdentityView;

/**
 * 身份鉴权与目录查询对外接口。
 * <p>提供基于网关 API Key 的鉴权、按 ID 查询用户视图、更新 Key 最近使用时间以及手动触发身份快照热加载能力；
 * 鉴权仅依赖内存快照中的 SHA-256 哈希索引，不接收或持久化明文密钥。</p>
 */
public interface IdentityApi {

    /**
     * 使用明文网关 Key 进行鉴权：内部计算 SHA-256 哈希并匹配快照，仅当 Key 与所属用户状态均为 active 时返回主体信息。
     */
    Optional<AuthenticatedPrincipal> authenticateGatewayKey(String plainKey);

    /** 按用户 ID 从内存快照中查询用户身份视图。 */
    Optional<UserIdentityView> findUserById(long userId);

    /** 更新指定 API Key 的最近使用时间（仅持久化记录，不阻塞鉴权结果）。 */
    void touchKeyLastUsed(long apiKeyId);

    /** 立即从数据库重建并热加载内存身份快照。 */
    void reloadNow();
}
