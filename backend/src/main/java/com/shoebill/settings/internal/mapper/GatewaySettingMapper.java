package com.shoebill.settings.internal.mapper;

import com.shoebill.settings.internal.mapper.entity.GatewaySettingRow;
import java.util.List;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

@Mapper
public interface GatewaySettingMapper {
    List<GatewaySettingRow> selectAll();

    GatewaySettingRow selectByKey(@Param("settingKey") String settingKey);

    int insert(GatewaySettingRow row);

    int updateValueByKey(@Param("settingKey") String settingKey, @Param("settingValue") String settingValue);
}
