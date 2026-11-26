package com.soartv.user.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.soartv.user.entity.RefreshToken;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Param;

public interface RefreshTokenMapper extends BaseMapper<RefreshToken> {

    @Insert("INSERT INTO sys_user_role(user_id, role_id) VALUES(#{userId}, #{roleId})")
    int linkRole(@Param("userId") Long userId, @Param("roleId") Long roleId);
}
