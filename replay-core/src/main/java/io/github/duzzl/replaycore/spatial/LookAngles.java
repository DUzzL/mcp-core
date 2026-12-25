package io.github.duzzl.replaycore.spatial;

/**
 * Minecraft camera angles: yaw 0 looks south (+z), 90 west (-x), 180/-180 north, -90 east; pitch -90 looks
 * up, 90 looks down.
 */
public record LookAngles(float yaw, float pitch) {
	public static LookAngles between(double fromX, double fromY, double fromZ, double toX, double toY, double toZ) {
		double dx = toX - fromX;
		double dy = toY - fromY;
		double dz = toZ - fromZ;
		double horizontal = Math.sqrt(dx * dx + dz * dz);
		float yaw = horizontal < 1e-9 ? 0f : (float) Math.toDegrees(Math.atan2(-dx, dz));
		float pitch = (float) -Math.toDegrees(Math.atan2(dy, horizontal));
		return new LookAngles(round(yaw), round(pitch));
	}

	private static float round(float value) {
		return Math.round(value * 10f) / 10f;
	}
}
