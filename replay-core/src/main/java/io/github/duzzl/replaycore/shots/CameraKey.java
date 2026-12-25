package io.github.duzzl.replaycore.shots;

/**
 * A camera keyframe: time in video milliseconds (relative to the shot start inside a shot, absolute in a
 * compiled plan), position in blocks and rotation in degrees (Minecraft convention; yaw may exceed +-180
 * after unwrapping so interpolation never spins the long way round).
 */
public record CameraKey(long timeMs, double x, double y, double z, float yaw, float pitch, float roll) {
	public CameraKey withTime(long newTime) {
		return new CameraKey(newTime, x, y, z, yaw, pitch, roll);
	}

	public CameraKey withYaw(float newYaw) {
		return new CameraKey(timeMs, x, y, z, newYaw, pitch, roll);
	}

	public CameraKey withRotation(float newYaw, float newPitch) {
		return new CameraKey(timeMs, x, y, z, newYaw, newPitch, roll);
	}
}
