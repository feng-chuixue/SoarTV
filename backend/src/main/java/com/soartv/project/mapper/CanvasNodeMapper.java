package com.soartv.project.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.soartv.project.entity.CanvasNode;
import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Param;

public interface CanvasNodeMapper extends BaseMapper<CanvasNode> {

    /** 画布保存时对已移除节点做物理删除，避免逻辑删除与唯一键冲突。 */
    @Delete("DELETE FROM canvas_node WHERE id = #{id}")
    int hardDelete(@Param("id") Long id);
}
