package cn.orinconsole.autonomous.contract;

/**
 * Autonomous ROS 2 perception and navigation mission types.
 */
public enum MissionKind {
    LIDAR_GUARD("雷达警戒避障", false),
    LINE_FOLLOW("视觉自主巡线", true),
    OBJECT_TRACK("视觉目标追踪", true),
    SELF_DRIVE("车道自主驾驶", false);

    public final String displayTitle;
    public final boolean supportsColorPicking;

    MissionKind(String displayTitle, boolean supportsColorPicking) {
        this.displayTitle = displayTitle;
        this.supportsColorPicking = supportsColorPicking;
    }
}
