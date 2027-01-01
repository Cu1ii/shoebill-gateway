package com.shoebill.inference.internal.mapper;

import com.shoebill.inference.internal.entity.InferenceRequestRow;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

@Mapper
public interface InferenceRequestMapper {

    int insertIgnore(InferenceRequestRow row);

    InferenceRequestRow selectByRequestId(@Param("requestId") String requestId);
}
