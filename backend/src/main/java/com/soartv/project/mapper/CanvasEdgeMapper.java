package com.soartv.project.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.soartv.project.entity.CanvasEdge;
import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Param;

public interface CanvasEdgeMapper extends BaseMapper<CanvasEdge> {

    @Delete("DELETE FROM canvas_edge WHERE id = #{id}")
    int hardDelete(@Param("id") Long id);
}
