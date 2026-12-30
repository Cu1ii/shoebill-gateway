package com.shoebill.gateway.mapper;

import com.shoebill.gateway.mapper.entity.GatewaySettingRow;
import java.util.List;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

@Mapper
public interface GatewaySettingMapper {
    List<GatewaySettingRow> selectAllForSnapshot();

    GatewaySettingRow selectByKey(@Param("settingKey") String settingKey);

    int insert(GatewaySettingRow row);

    int updateValueByKey(@Param("settingKey") String settingKey, @Param("settingValue") String settingValue);
}
