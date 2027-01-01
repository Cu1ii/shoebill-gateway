package com.shoebill.inference.internal.mapper;

import com.shoebill.inference.internal.entity.InferenceAttemptRow;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.util.List;

@Mapper
public interface InferenceAttemptMapper {

    int insertIgnore(InferenceAttemptRow row);

    int insertBatch(@Param("items") List<InferenceAttemptRow> items);

    List<InferenceAttemptRow> selectByRequestId(@Param("requestId") String requestId);
}
