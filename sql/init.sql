-- =============================================================
--  教室管理信息系统  数据库初始化脚本（完整版）
--  DBMS  : MySQL 8.0
--  库名  : ks（与 application.yml 中 jdbc:mysql://localhost:3306/ks 一致）
--  执行  : mysql --default-character-set=utf8mb4 -uroot -p < init.sql
--
--  脚本结构：
--    1. 建库（IF NOT EXISTS）
--    2. 清空旧对象（视图 / 表），可重复执行
--    3. 建表（12 张）
--    4. 视图（3 个）
--    5. 函数（1 个）
--    6. 存储过程（4 个：审批 / 取消 / 候补递补 / 空闲教室查询）
--    7. 触发器（1 个）
--    8. 事件（1 个）
--    9. 演示数据
--   10. 账号与权限（2 个）
--  注意：本脚本会重建全部表，仅用于全新部署或重置演示库；
--        已上线运行的库请勿执行，增量补对象用 upgrade_20261216.sql。
-- =============================================================

CREATE DATABASE IF NOT EXISTS ks DEFAULT CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci;
USE ks;
SET NAMES utf8mb4;

-- =============================================================
--  2. 清空旧对象（先子表后父表，临时关闭外键检查保证可重复执行）
-- =============================================================
SET FOREIGN_KEY_CHECKS = 0;
DROP VIEW  IF EXISTS v_teacher_schedule;
DROP VIEW  IF EXISTS v_room_usage;
DROP VIEW  IF EXISTS v_room_occupy;
DROP TABLE IF EXISTS borrow_waitlist, room_lock, borrow, schedule, time_slot, room_equipment, equipment,
                     room, class_info, course, teacher, sys_user;
SET FOREIGN_KEY_CHECKS = 1;

-- ---------------- 1. 用户表（登录 / 注册） ----------------
CREATE TABLE sys_user (
    user_id    INT AUTO_INCREMENT PRIMARY KEY,
    username   VARCHAR(50)  NOT NULL UNIQUE COMMENT '登录名',
    password   VARCHAR(200) NOT NULL COMMENT 'PBKDF2 加盐哈希',
    real_name  VARCHAR(50)  COMMENT '真实姓名',
    role       VARCHAR(20)  NOT NULL DEFAULT 'TEACHER' COMMENT 'ADMIN / TEACHER',
    teacher_id INT          COMMENT '关联教师档案',
    created_at DATETIME     DEFAULT CURRENT_TIMESTAMP
) ENGINE = InnoDB COMMENT '系统用户';

-- ---------------- 2. 教师 ----------------
CREATE TABLE teacher (
    teacher_id INT AUTO_INCREMENT PRIMARY KEY,
    teacher_no VARCHAR(20) NOT NULL UNIQUE COMMENT '教师工号',
    name       VARCHAR(50) NOT NULL,
    gender     CHAR(1),
    title      VARCHAR(20) COMMENT '职称',
    dept       VARCHAR(50) COMMENT '所属院系',
    phone      VARCHAR(20)
) ENGINE = InnoDB COMMENT '教师信息';

-- ---------------- 3. 课程 ----------------
CREATE TABLE course (
    course_id      INT AUTO_INCREMENT PRIMARY KEY,
    course_no      VARCHAR(20) NOT NULL UNIQUE,
    name           VARCHAR(80) NOT NULL,
    credit         DECIMAL(3,1) COMMENT '学分',
    hours          INT COMMENT '学时',
    course_type    VARCHAR(20) COMMENT '必修/选修',
    need_equipment VARCHAR(50) COMMENT '上课所需设备'
) ENGINE = InnoDB COMMENT '课程信息';

-- ---------------- 4. 班级 ----------------
CREATE TABLE class_info (
    class_id      INT AUTO_INCREMENT PRIMARY KEY,
    class_no      VARCHAR(20) NOT NULL UNIQUE,
    name          VARCHAR(50) NOT NULL,
    major         VARCHAR(50),
    grade         VARCHAR(10),
    student_count INT COMMENT '班级人数'
) ENGINE = InnoDB COMMENT '班级信息';

-- ---------------- 5. 教室 ----------------
CREATE TABLE room (
    room_id   INT AUTO_INCREMENT PRIMARY KEY,
    room_no   VARCHAR(20) NOT NULL UNIQUE COMMENT '房间号',
    building  VARCHAR(30) NOT NULL COMMENT '楼栋',
    floor     INT,
    capacity  INT NOT NULL COMMENT '容纳人数',
    room_type VARCHAR(20) COMMENT '普通/多媒体/机房/阶梯',
    status    VARCHAR(10) DEFAULT '可用' COMMENT '可用/维修',
    CONSTRAINT ck_capacity CHECK (capacity > 0)
) ENGINE = InnoDB COMMENT '教室信息';

-- ---------------- 6. 设备（与教室多对多） ----------------
CREATE TABLE equipment (
    equip_id INT AUTO_INCREMENT PRIMARY KEY,
    name     VARCHAR(30) NOT NULL UNIQUE
) ENGINE = InnoDB COMMENT '设备字典';

CREATE TABLE room_equipment (
    room_id  INT NOT NULL,
    equip_id INT NOT NULL,
    PRIMARY KEY (room_id, equip_id),
    CONSTRAINT fk_re_room  FOREIGN KEY (room_id)  REFERENCES room (room_id)      ON DELETE CASCADE,
    CONSTRAINT fk_re_equip FOREIGN KEY (equip_id) REFERENCES equipment (equip_id) ON DELETE CASCADE
) ENGINE = InnoDB COMMENT '教室-设备';

-- ---------------- 7. 时间段 ----------------
CREATE TABLE time_slot (
    slot_id    INT AUTO_INCREMENT PRIMARY KEY,
    day_of_week TINYINT NOT NULL COMMENT '1=周一 … 7=周日',
    section_no  TINYINT NOT NULL COMMENT '第几大节',
    start_time  TIME NOT NULL,
    end_time    TIME NOT NULL,
    UNIQUE KEY uk_slot (day_of_week, section_no),
    CONSTRAINT ck_time CHECK (start_time < end_time)
) ENGINE = InnoDB COMMENT '时间段';

-- ---------------- 8. 排课（教室 × 时间段 的联系实体化） ----------------
CREATE TABLE schedule (
    schedule_id INT AUTO_INCREMENT PRIMARY KEY,
    room_id     INT NOT NULL,
    slot_id     INT NOT NULL,
    course_id   INT NOT NULL,
    teacher_id  INT NOT NULL,
    class_id    INT NOT NULL,
    start_week  TINYINT NOT NULL COMMENT '起始周',
    end_week    TINYINT NOT NULL COMMENT '结束周',
    week_type   VARCHAR(4) DEFAULT '全' COMMENT '全/单/双',
    UNIQUE KEY uk_room_slot_week (room_id, slot_id, start_week, end_week, week_type),
    KEY idx_schedule_slot_week (slot_id, start_week, end_week),
    CONSTRAINT fk_sc_room    FOREIGN KEY (room_id)    REFERENCES room (room_id),
    CONSTRAINT fk_sc_slot    FOREIGN KEY (slot_id)    REFERENCES time_slot (slot_id),
    CONSTRAINT fk_sc_course  FOREIGN KEY (course_id)  REFERENCES course (course_id),
    CONSTRAINT fk_sc_teacher FOREIGN KEY (teacher_id) REFERENCES teacher (teacher_id),
    CONSTRAINT fk_sc_class   FOREIGN KEY (class_id)   REFERENCES class_info (class_id)
) ENGINE = InnoDB COMMENT '排课安排';

-- ---------------- 9. 借用 ----------------
CREATE TABLE borrow (
    borrow_id   INT AUTO_INCREMENT PRIMARY KEY,
    room_id     INT NOT NULL,
    slot_id     INT NOT NULL,
    teacher_id  INT NOT NULL,
    borrow_date DATE NOT NULL,
    purpose     VARCHAR(100),
    status      VARCHAR(10) DEFAULT '待审批' COMMENT '待审批/已批准/已驳回/已取消',
    approver    VARCHAR(50),
    apply_time  DATETIME DEFAULT CURRENT_TIMESTAMP,
    KEY idx_borrow_room_date (room_id, slot_id, borrow_date, status),
    CONSTRAINT fk_bw_room    FOREIGN KEY (room_id)    REFERENCES room (room_id),
    CONSTRAINT fk_bw_slot    FOREIGN KEY (slot_id)    REFERENCES time_slot (slot_id),
    CONSTRAINT fk_bw_teacher FOREIGN KEY (teacher_id) REFERENCES teacher (teacher_id)
) ENGINE = InnoDB COMMENT '教室借用/预约申请';

-- 预约锁定表：批准后才写入，唯一键保证同一教室+日期+大节只有一条生效锁定
CREATE TABLE room_lock (
    lock_id   INT AUTO_INCREMENT PRIMARY KEY,
    room_id   INT NOT NULL,
    slot_id   INT NOT NULL,
    lock_date DATE NOT NULL,
    borrow_id INT NOT NULL COMMENT '对应的已批准预约记录',
    locked_at DATETIME DEFAULT CURRENT_TIMESTAMP,
    UNIQUE KEY uk_room_lock (room_id, slot_id, lock_date),
    UNIQUE KEY uk_room_lock_borrow (borrow_id),
    CONSTRAINT fk_lock_room   FOREIGN KEY (room_id)   REFERENCES room (room_id) ON DELETE CASCADE,
    CONSTRAINT fk_lock_slot   FOREIGN KEY (slot_id)   REFERENCES time_slot (slot_id),
    CONSTRAINT fk_lock_borrow FOREIGN KEY (borrow_id) REFERENCES borrow (borrow_id) ON DELETE CASCADE
) ENGINE = InnoDB COMMENT '教室预约锁定（批准后生成）';

-- 候补队列表：时段已被锁定时登记，锁定释放后按 queue_time 先后递补
CREATE TABLE borrow_waitlist (
    wait_id     INT AUTO_INCREMENT PRIMARY KEY,
    room_id     INT NOT NULL,
    slot_id     INT NOT NULL,
    borrow_date DATE NOT NULL,
    teacher_id  INT NOT NULL,
    purpose     VARCHAR(100),
    status      VARCHAR(10) DEFAULT '候补中' COMMENT '候补中/已转正/已取消',
    queue_time  DATETIME DEFAULT CURRENT_TIMESTAMP COMMENT '排队时间，先到先得',
    promoted_at DATETIME NULL COMMENT '转正时间',
    borrow_id   INT NULL COMMENT '转正后生成的待审批借用记录',
    KEY idx_wait_slot (room_id, slot_id, borrow_date, status, queue_time),
    KEY idx_wait_teacher (teacher_id),
    CONSTRAINT fk_wait_room    FOREIGN KEY (room_id)    REFERENCES room (room_id) ON DELETE CASCADE,
    CONSTRAINT fk_wait_slot    FOREIGN KEY (slot_id)    REFERENCES time_slot (slot_id),
    CONSTRAINT fk_wait_teacher FOREIGN KEY (teacher_id) REFERENCES teacher (teacher_id) ON DELETE CASCADE,
    CONSTRAINT fk_wait_borrow  FOREIGN KEY (borrow_id)  REFERENCES borrow (borrow_id) ON DELETE SET NULL
) ENGINE = InnoDB COMMENT '教室预约候补队列';

-- -------------------------------------------------------------
--  10. 视图：教室占用（排课 + 已批准借用 合并）
--  空闲判定 = 教室全集 - 本视图筛出的占用集合
-- -------------------------------------------------------------
CREATE OR REPLACE VIEW v_room_occupy AS
SELECT room_id, slot_id, start_week, end_week, NULL AS occupy_date, '排课' AS occupy_type
FROM schedule
UNION ALL
SELECT room_id, slot_id, 1 AS start_week, 20 AS end_week, borrow_date AS occupy_date, '借用' AS occupy_type
FROM borrow WHERE status = '已批准';

-- -------------------------------------------------------------
--  11. 视图：教室利用率
-- -------------------------------------------------------------
CREATE OR REPLACE VIEW v_room_usage AS
SELECT r.room_id,
       r.room_no,
       r.building,
       r.capacity,
       COUNT(s.schedule_id) AS used_slots,
       ROUND(COUNT(s.schedule_id) / (SELECT COUNT(*) FROM time_slot) * 100, 1) AS usage_rate
FROM room r
LEFT JOIN schedule s ON s.room_id = r.room_id
GROUP BY r.room_id, r.room_no, r.building, r.capacity;

-- -------------------------------------------------------------
--  12. 视图：教师课表
-- -------------------------------------------------------------
CREATE OR REPLACE VIEW v_teacher_schedule AS
SELECT t.teacher_id, t.name AS teacher_name, c.name AS course_name,
       r.building, r.room_no, ts.day_of_week, ts.section_no,
       ts.start_time, ts.end_time, s.start_week, s.end_week
FROM schedule s
JOIN teacher t   ON t.teacher_id = s.teacher_id
JOIN course c    ON c.course_id  = s.course_id
JOIN room r      ON r.room_id    = s.room_id
JOIN time_slot ts ON ts.slot_id  = s.slot_id;

-- -------------------------------------------------------------
--  13. 函数：查询某间教室的利用率（%）
-- -------------------------------------------------------------
DROP FUNCTION IF EXISTS fn_room_usage_rate;
DELIMITER $$
CREATE FUNCTION fn_room_usage_rate(p_room_id INT) RETURNS DECIMAL(5,1)
READS SQL DATA
BEGIN
    DECLARE v_rate DECIMAL(5,1) DEFAULT 0.0;
    SELECT COALESCE(usage_rate, 0) INTO v_rate FROM v_room_usage WHERE room_id = p_room_id;
    RETURN v_rate;
END$$
DELIMITER ;

-- -------------------------------------------------------------
--  14. 存储过程：预约审批 / 取消 / 候补递补
--      批准后才写入 room_lock 锁定；取消已批准预约时释放锁定并
--      把候补队列第 1 位转为待审批申请
-- -------------------------------------------------------------
DROP PROCEDURE IF EXISTS sp_promote_waitlist;
DELIMITER $$
CREATE PROCEDURE sp_promote_waitlist(
    IN  p_room_id INT,
    IN  p_slot_id INT,
    IN  p_date    DATE,
    OUT p_msg     VARCHAR(200)
)
BEGIN
    DECLARE v_wait_id  INT DEFAULT NULL;
    DECLARE v_teacher  INT;
    DECLARE v_purpose  VARCHAR(100);
    DECLARE v_new_id   INT;
    DECLARE v_tname    VARCHAR(50);

    SET p_msg = NULL;

    -- 该时段仍被锁定时不递补
    IF NOT EXISTS (SELECT 1 FROM room_lock
                    WHERE room_id = p_room_id AND slot_id = p_slot_id AND lock_date = p_date) THEN
        SELECT wait_id, teacher_id, purpose
          INTO v_wait_id, v_teacher, v_purpose
          FROM borrow_waitlist
         WHERE room_id = p_room_id AND slot_id = p_slot_id
           AND borrow_date = p_date AND status = '候补中'
         ORDER BY queue_time, wait_id
         LIMIT 1
           FOR UPDATE;

        IF v_wait_id IS NOT NULL THEN
            INSERT INTO borrow(room_id, slot_id, teacher_id, borrow_date, purpose, status)
            VALUES (p_room_id, p_slot_id, v_teacher, p_date, v_purpose, '待审批');
            SET v_new_id = LAST_INSERT_ID();

            UPDATE borrow_waitlist
               SET status = '已转正', promoted_at = NOW(), borrow_id = v_new_id
             WHERE wait_id = v_wait_id;

            SELECT name INTO v_tname FROM teacher WHERE teacher_id = v_teacher;
            SET p_msg = CONCAT('候补第 1 位「', COALESCE(v_tname, '未知教师'),
                               '」已按顺序转为待审批申请');
        END IF;
    END IF;
END$$
DELIMITER ;

DROP PROCEDURE IF EXISTS sp_audit_borrow;
DELIMITER $$
CREATE PROCEDURE sp_audit_borrow(
    IN  p_borrow_id INT,
    IN  p_action    VARCHAR(10),
    IN  p_approver  VARCHAR(50),
    OUT p_result    VARCHAR(255)
)
BEGIN
    DECLARE v_status VARCHAR(10) DEFAULT NULL;
    DECLARE v_room   INT;
    DECLARE v_slot   INT;
    DECLARE v_date   DATE;
    DECLARE v_err    VARCHAR(128) DEFAULT '';
    DECLARE v_promo  VARCHAR(200) DEFAULT NULL;

    -- SIGNAL SQLSTATE '45000' 的默认错误码是 1644，必须按 SQLSTATE 捕获
    DECLARE EXIT HANDLER FOR SQLSTATE '45000'
    BEGIN
        GET DIAGNOSTICS CONDITION 1 v_err = MESSAGE_TEXT;
        ROLLBACK;
        SET p_result = CONCAT('失败：', v_err);
    END;
    -- 唯一键冲突：并发审批时被 uk_room_lock 拦下
    DECLARE EXIT HANDLER FOR 1062
    BEGIN
        ROLLBACK;
        SET p_result = '失败：该教室该时段已被锁定（已有已批准预约），不能重复批准';
    END;
    DECLARE EXIT HANDLER FOR SQLEXCEPTION
    BEGIN
        ROLLBACK;
        SET p_result = '失败：数据库执行异常，审批未生效';
    END;

    START TRANSACTION;

    SELECT status, room_id, slot_id, borrow_date
      INTO v_status, v_room, v_slot, v_date
      FROM borrow WHERE borrow_id = p_borrow_id
       FOR UPDATE;

    IF v_status IS NULL THEN
        ROLLBACK;
        SET p_result = '失败：借用记录不存在';
    ELSEIF v_status <> '待审批' THEN
        ROLLBACK;
        SET p_result = CONCAT('失败：当前状态为「', v_status, '」，只有待审批记录可审批');
    ELSEIF p_action NOT IN ('通过', '驳回') THEN
        ROLLBACK;
        SET p_result = '失败：审批动作只能是「通过」或「驳回」';
    ELSEIF p_action = '通过' THEN
        -- 触发器先复核教室维修与重复批准，再写入锁定记录（唯一键兜底）
        UPDATE borrow
           SET status = '已批准', approver = COALESCE(NULLIF(p_approver, ''), 'system')
         WHERE borrow_id = p_borrow_id;
        INSERT INTO room_lock(room_id, slot_id, lock_date, borrow_id)
        VALUES (v_room, v_slot, v_date, p_borrow_id);
        COMMIT;
        SET p_result = '成功：已批准并锁定该教室该时段';
    ELSE
        UPDATE borrow
           SET status = '已驳回', approver = COALESCE(NULLIF(p_approver, ''), 'system')
         WHERE borrow_id = p_borrow_id;
        CALL sp_promote_waitlist(v_room, v_slot, v_date, v_promo);
        COMMIT;
        SET p_result = CONCAT('成功：已驳回', IFNULL(CONCAT('；', v_promo), ''));
    END IF;
END$$
DELIMITER ;

DROP PROCEDURE IF EXISTS sp_cancel_borrow;
DELIMITER $$
CREATE PROCEDURE sp_cancel_borrow(
    IN  p_borrow_id INT,
    IN  p_operator  VARCHAR(50),
    OUT p_result    VARCHAR(255)
)
BEGIN
    DECLARE v_status VARCHAR(10) DEFAULT NULL;
    DECLARE v_room   INT;
    DECLARE v_slot   INT;
    DECLARE v_date   DATE;
    DECLARE v_promo  VARCHAR(200) DEFAULT NULL;

    DECLARE EXIT HANDLER FOR SQLEXCEPTION
    BEGIN
        ROLLBACK;
        SET p_result = '失败：数据库执行异常，取消未生效';
    END;

    START TRANSACTION;

    SELECT status, room_id, slot_id, borrow_date
      INTO v_status, v_room, v_slot, v_date
      FROM borrow WHERE borrow_id = p_borrow_id
       FOR UPDATE;

    IF v_status IS NULL THEN
        ROLLBACK;
        SET p_result = '失败：借用记录不存在';
    ELSEIF v_status NOT IN ('待审批', '已批准') THEN
        ROLLBACK;
        SET p_result = CONCAT('失败：当前状态为「', v_status, '」，不能取消');
    ELSE
        UPDATE borrow
           SET status = '已取消',
               approver = COALESCE(approver, COALESCE(NULLIF(p_operator, ''), 'system'))
         WHERE borrow_id = p_borrow_id;

        IF v_status = '已批准' THEN
            DELETE FROM room_lock WHERE borrow_id = p_borrow_id;
        END IF;

        -- 已批准取消后释放了锁定；待审批取消后若时段本就空闲，也顺延候补
        CALL sp_promote_waitlist(v_room, v_slot, v_date, v_promo);
        COMMIT;
        SET p_result = CONCAT(
            IF(v_status = '已批准', '成功：已取消并释放锁定', '成功：已取消'),
            IFNULL(CONCAT('；', v_promo), '')
        );
    END IF;
END$$
DELIMITER ;

-- -------------------------------------------------------------
--  15. 存储过程：空闲教室查询（星期、大节、周次区间、单双周、最小容量）
-- -------------------------------------------------------------
DROP PROCEDURE IF EXISTS sp_free_rooms;
DELIMITER $$
CREATE PROCEDURE sp_free_rooms(
    IN p_day          TINYINT,
    IN p_section      TINYINT,
    IN p_start_week   TINYINT,
    IN p_end_week     TINYINT,
    IN p_week_type    VARCHAR(4),
    IN p_min_capacity INT
)
BEGIN
    SELECT r.room_id, r.room_no, r.building, r.floor, r.capacity, r.room_type,
           (SELECT GROUP_CONCAT(e.name ORDER BY e.equip_id SEPARATOR '、')
              FROM room_equipment re JOIN equipment e ON e.equip_id = re.equip_id
             WHERE re.room_id = r.room_id) AS equipments
      FROM room r
      JOIN time_slot ts ON ts.day_of_week = p_day AND ts.section_no = p_section
     WHERE r.status = '可用'
       AND r.capacity >= p_min_capacity
       AND NOT EXISTS (
             SELECT 1 FROM schedule s
              WHERE s.room_id = r.room_id AND s.slot_id = ts.slot_id
                AND s.start_week <= p_end_week AND s.end_week >= p_start_week
                AND (s.week_type = '全' OR p_week_type = '全' OR s.week_type = p_week_type)
           )
     ORDER BY r.building, r.room_no;
END$$
DELIMITER ;

-- -------------------------------------------------------------
--  16. 触发器：借用记录被改为"已批准"之前做最后一道校验
-- -------------------------------------------------------------
DROP TRIGGER IF EXISTS trg_borrow_before_update;
DELIMITER $$
CREATE TRIGGER trg_borrow_before_update
BEFORE UPDATE ON borrow FOR EACH ROW
BEGIN
    IF NEW.status = '已批准' AND OLD.status <> '已批准' THEN
        IF (SELECT status FROM room WHERE room_id = NEW.room_id) = '维修' THEN
            SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = '教室维修中，不能批准预约';
        END IF;
        IF EXISTS (SELECT 1 FROM borrow
                   WHERE room_id = NEW.room_id AND slot_id = NEW.slot_id
                     AND borrow_date = NEW.borrow_date AND status = '已批准'
                     AND borrow_id <> NEW.borrow_id) THEN
            SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = '该教室该时段已有已批准的预约（已锁定），不能重复批准';
        END IF;
        IF NEW.approver IS NULL OR NEW.approver = '' THEN
            SET NEW.approver = 'system';
        END IF;
    END IF;
END$$
DELIMITER ;

-- -------------------------------------------------------------
--  17. 事件：每周日凌晨 3 点清理 30 天前已结束的驳回/取消借用记录
-- -------------------------------------------------------------
DROP EVENT IF EXISTS ev_purge_expired_borrow;
CREATE EVENT ev_purge_expired_borrow
ON SCHEDULE EVERY 1 WEEK
  STARTS TIMESTAMP(DATE_ADD(CURDATE(), INTERVAL (6 - WEEKDAY(CURDATE())) DAY), '03:00:00')
ON COMPLETION PRESERVE ENABLE
COMMENT '清理 30 天前已结束的驳回/取消借用记录'
DO
  DELETE FROM borrow
   WHERE status IN ('已驳回', '已取消')
     AND borrow_date < CURDATE() - INTERVAL 30 DAY;

-- =============================================================
--  18. 演示数据
-- =============================================================
INSERT INTO equipment (equip_id, name) VALUES
 (1,'投影仪'), (2,'空调'), (3,'音响'), (4,'电子白板'), (5,'电脑');

INSERT INTO teacher (teacher_id, teacher_no, name, gender, title, dept, phone) VALUES
 (1,'T001','宋冠武','男','教授','软件工程系','13800000001'),
 (2,'T002','李静','女','副教授','软件工程系','13800000002'),
 (3,'T003','王海涛','男','讲师','计算机科学系','13800000003'),
 (4,'T004','赵敏','女','讲师','计算机科学系','13800000004'),
 (5,'T005','陈立','男','副教授','网络工程系','13800000005'),
 (6,'T006','周雅','女','助教','软件工程系','13800000006'),
 (7,'T007','刘建国','男','教授','计算机科学系','13800000007'),
 (8,'T008','孙晓','女','讲师','网络工程系','13800000008');

INSERT INTO course (course_id, course_no, name, credit, hours, course_type, need_equipment) VALUES
 (1,'C001','数据库系统原理',4.0,64,'必修','投影仪'),
 (2,'C002','数据库系统设计与开发实训',2.0,32,'必修','电脑'),
 (3,'C003','Java 程序设计',4.0,64,'必修','电脑'),
 (4,'C004','计算机网络',3.5,56,'必修','投影仪'),
 (5,'C005','操作系统',4.0,64,'必修','投影仪'),
 (6,'C006','软件工程导论',3.0,48,'必修','投影仪'),
 (7,'C007','数据结构',4.0,64,'必修','电子白板'),
 (8,'C008','人工智能导论',2.0,32,'选修','投影仪');

INSERT INTO class_info (class_id, class_no, name, major, grade, student_count) VALUES
 (1,'RJ2301','软件工程2301班','软件工程','2023',42),
 (2,'RJ2302','软件工程2302班','软件工程','2023',40),
 (3,'JS2301','计算机科学2301班','计算机科学与技术','2023',45),
 (4,'JS2302','计算机科学2302班','计算机科学与技术','2023',44),
 (5,'WL2301','网络工程2301班','网络工程','2023',38),
 (6,'RJ2401','软件工程2401班','软件工程','2024',46);

INSERT INTO room (room_id, room_no, building, floor, capacity, room_type, status) VALUES
 (1,'A101','融通楼',1,60,'多媒体','可用'),
 (2,'A102','融通楼',1,60,'多媒体','可用'),
 (3,'A103','融通楼',1,120,'阶梯','可用'),
 (4,'A201','融通楼',2,45,'普通','可用'),
 (5,'A202','融通楼',2,45,'普通','可用'),
 (6,'B101','博学楼',1,50,'机房','可用'),
 (7,'B102','博学楼',1,50,'机房','可用'),
 (8,'B201','博学楼',2,80,'多媒体','可用'),
 (9,'B202','博学楼',2,40,'普通','维修'),
 (10,'B301','博学楼',3,150,'阶梯','可用');

INSERT INTO room_equipment (room_id, equip_id) VALUES
 (1,1),(1,2),(1,3),(2,1),(2,2),(3,1),(3,2),(3,3),(3,4),
 (4,2),(5,2),(6,1),(6,2),(6,5),(7,1),(7,2),(7,5),
 (8,1),(8,2),(8,3),(10,1),(10,2),(10,3);

INSERT INTO time_slot (slot_id, day_of_week, section_no, start_time, end_time) VALUES
 (1,1,1,'08:00','09:40'),(2,1,2,'10:00','11:40'),(3,1,3,'14:00','15:40'),(4,1,4,'16:00','17:40'),(5,1,5,'19:00','20:40'),
 (6,2,1,'08:00','09:40'),(7,2,2,'10:00','11:40'),(8,2,3,'14:00','15:40'),(9,2,4,'16:00','17:40'),(10,2,5,'19:00','20:40'),
 (11,3,1,'08:00','09:40'),(12,3,2,'10:00','11:40'),(13,3,3,'14:00','15:40'),(14,3,4,'16:00','17:40'),(15,3,5,'19:00','20:40'),
 (16,4,1,'08:00','09:40'),(17,4,2,'10:00','11:40'),(18,4,3,'14:00','15:40'),(19,4,4,'16:00','17:40'),(20,4,5,'19:00','20:40'),
 (21,5,1,'08:00','09:40'),(22,5,2,'10:00','11:40'),(23,5,3,'14:00','15:40'),(24,5,4,'16:00','17:40'),(25,5,5,'19:00','20:40');

INSERT INTO schedule (room_id, slot_id, course_id, teacher_id, class_id, start_week, end_week, week_type) VALUES
 (1, 1,1,1,1,1,16,'全'),
 (1, 2,1,1,2,1,16,'全'),
 (3, 3,2,2,1,1,16,'全'),
 (3, 4,2,2,2,1,16,'全'),
 (6, 6,3,3,3,1,16,'全'),
 (6, 7,3,3,4,1,16,'全'),
 (7, 8,3,4,5,1,16,'全'),
 (8,11,4,5,3,1,16,'全'),
 (8,12,4,5,4,1,16,'全'),
 (2,13,5,7,1,1,16,'全'),
 (2,14,5,7,2,1,16,'全'),
 (4,16,6,6,5,1,16,'全'),
 (5,17,7,4,3,1,16,'全'),
 (10,21,8,8,6,1,16,'全');

INSERT INTO borrow (room_id, slot_id, teacher_id, borrow_date, purpose, status, approver) VALUES
 (3, 5, 3, '2026-12-10', '数据库实训小组答辩', '已批准', 'admin'),
 (8, 9, 6, '2026-12-11', '软件工程课程研讨会', '待审批', NULL),
 (10,15, 8, '2026-12-12', '人工智能讲座', '已批准', 'admin'),
 (4,19, 5, '2026-12-09', '网络工程补课', '已驳回', 'admin');

-- 演示数据里已批准的预约同步生成锁定记录
INSERT INTO room_lock(room_id, slot_id, lock_date, borrow_id)
SELECT room_id, slot_id, borrow_date, borrow_id FROM borrow WHERE status = '已批准';

-- =============================================================
--  19. 账号与权限（最小权限原则）
--  ks_app：应用账号，只授 ks 库增删改查 + 执行存储过程/函数
--  ks_ro ：只读账号，供报表与手工查询使用
-- =============================================================
CREATE USER IF NOT EXISTS 'ks_app'@'localhost' IDENTIFIED BY 'Ks_app@2026';
CREATE USER IF NOT EXISTS 'ks_app'@'127.0.0.1' IDENTIFIED BY 'Ks_app@2026';
ALTER USER 'ks_app'@'localhost' IDENTIFIED BY 'Ks_app@2026';
ALTER USER 'ks_app'@'127.0.0.1' IDENTIFIED BY 'Ks_app@2026';
GRANT SELECT, INSERT, UPDATE, DELETE, EXECUTE ON ks.* TO 'ks_app'@'localhost';
GRANT SELECT, INSERT, UPDATE, DELETE, EXECUTE ON ks.* TO 'ks_app'@'127.0.0.1';

CREATE USER IF NOT EXISTS 'ks_ro'@'localhost' IDENTIFIED BY 'Ks_ro@2026';
CREATE USER IF NOT EXISTS 'ks_ro'@'127.0.0.1' IDENTIFIED BY 'Ks_ro@2026';
ALTER USER 'ks_ro'@'localhost' IDENTIFIED BY 'Ks_ro@2026';
ALTER USER 'ks_ro'@'127.0.0.1' IDENTIFIED BY 'Ks_ro@2026';
GRANT SELECT ON ks.* TO 'ks_ro'@'localhost';
GRANT SELECT ON ks.* TO 'ks_ro'@'127.0.0.1';

FLUSH PRIVILEGES;
