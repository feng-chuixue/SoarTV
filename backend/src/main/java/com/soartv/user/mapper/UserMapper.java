package com.soartv.user.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.soartv.user.entity.User;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;

public interface UserMapper extends BaseMapper<User> {

    @Select("SELECT r.code FROM sys_role r JOIN sys_user_role ur ON ur.role_id = r.id WHERE ur.user_id = #{userId}")
    List<String> findRoleCodes(@Param("userId") Long userId);
}
