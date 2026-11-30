package com.soartv.project.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableLogic;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

@Data
@TableName("project")
public class Project {

    @TableId(type = IdType.AUTO)
    private Long id;
    private Long userId;
    /** 云端项目 id：本地为主模式下与云端副本的绑定；null = 纯本地，不参与同步。 */
    private Long cloudProjectId;
    private String name;
    private String description;
    private String coverUrl;
    private String folder;
    private String status;
    /** 这个项目最后打开的画布：从项目库再进来时用它恢复，避免总是画布 1。 */
    private Long lastCanvasId;
    @TableLogic
    private Integer deleted;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
}
