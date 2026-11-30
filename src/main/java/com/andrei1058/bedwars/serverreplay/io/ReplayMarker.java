package com.andrei1058.bedwars.serverreplay.io;

/**
 * ReplayMod 时间轴书签模型（对应 markers.json 数组元素）。
 */
public final class ReplayMarker {

    private final int realTimestamp;
    private final Value value;

    public ReplayMarker(int realTimestamp, String name, double x, double y, double z, float yaw, float pitch) {
        this(realTimestamp, name, x, y, z, yaw, pitch, 0.0F);
    }

    public ReplayMarker(int realTimestamp, String name, double x, double y, double z, float yaw, float pitch, float roll) {
        this.realTimestamp = Math.max(0, realTimestamp);
        this.value = new Value(name, new Position(x, y, z, yaw, pitch, roll));
    }

    public int getRealTimestamp() {
        return realTimestamp;
    }

    public Value getValue() {
        return value;
    }

    public static final class Value {
        private final String name;
        private final Position position;

        public Value(String name, Position position) {
            this.name = name;
            this.position = position;
        }

        public String getName() {
            return name;
        }

        public Position getPosition() {
            return position;
        }
    }

    public static final class Position {
        private final double x;
        private final double y;
        private final double z;
        private final float yaw;
        private final float pitch;
        private final float roll;

        public Position(double x, double y, double z, float yaw, float pitch, float roll) {
            this.x = x;
            this.y = y;
            this.z = z;
            this.yaw = yaw;
            this.pitch = pitch;
            this.roll = roll;
        }

        public double getX() {
            return x;
        }

        public double getY() {
            return y;
        }

        public double getZ() {
            return z;
        }

        public float getYaw() {
            return yaw;
        }

        public float getPitch() {
            return pitch;
        }

        public float getRoll() {
            return roll;
        }
    }
}
