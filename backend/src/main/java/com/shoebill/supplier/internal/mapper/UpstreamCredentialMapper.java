package com.shoebill.supplier.internal.mapper;

import com.shoebill.supplier.internal.mapper.entity.UpstreamCredentialRow;
import java.time.LocalDateTime;
import java.util.List;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

@Mapper
public interface UpstreamCredentialMapper {

    UpstreamCredentialRow selectActiveByAccountCode(@Param("accountCode") String accountCode);

    UpstreamCredentialRow selectByCredentialCode(@Param("credentialCode") String credentialCode);

    List<UpstreamCredentialRow> selectAllActive();

    List<UpstreamCredentialRow> selectActiveByPlaintextPrefix(@Param("prefix") String prefix);

    List<UpstreamCredentialRow> selectActiveOAuthExpiringBefore(@Param("thresholdTime") LocalDateTime thresholdTime);

    int insert(UpstreamCredentialRow row);

    int updateByVersion(
            @Param("credentialCode") String credentialCode,
            @Param("expectedVersion") Long expectedVersion,
            @Param("secretCiphertext") String secretCiphertext,
            @Param("refreshTokenCiphertext") String refreshTokenCiphertext,
            @Param("idTokenCiphertext") String idTokenCiphertext,
            @Param("expiresTime") LocalDateTime expiresTime,
            @Param("credentialStatus") String credentialStatus,
            @Param("lastRefreshTime") LocalDateTime lastRefreshTime,
            @Param("lastRefreshError") String lastRefreshError
    );

    int updateStatusByVersion(
            @Param("credentialCode") String credentialCode,
            @Param("expectedVersion") Long expectedVersion,
            @Param("credentialStatus") String credentialStatus,
            @Param("lastRefreshError") String lastRefreshError
    );

    int softDeleteByAccountCode(@Param("accountCode") String accountCode);
}
