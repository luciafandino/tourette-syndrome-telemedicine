package server.model;

/**
 * One block of a monitoring recording, as received in a SUBMIT_MONITORING request, after ServerProtocol
 * has checked it. A full recording is 60 blocks of 1000 frames (10 minutes at 100 Hz).
 *
 * A record is a short immutable class: Java creates the constructor, the getters
 * (monitoringSessionID(), channels(), ...), equals, hashCode and toString automatically.
 */
public class MonitoringBlock {
    private final int monitoringSessionID; // session to which the block belongs
    private final int[] channels; // acquired channels: [0] (EMG), [1] (ECG) or [0, 1] (both)
    private final int blockIndex; // position of the block inside the recording: from 0 to 59
    private final int[][] frames; // the 1000 frames of the block. frames[i][c] is the raw value (0-1023) of channel c in frame i

    /**
     * Constructor of MonitoringBlock.
     * @param monitoringSessionID ID of the monitoring session (given by the database)
     * @param channels acquired channels
     * @param blockIndex position of the block inside the recording
     * @param frames the 1000 frames of the block
     */
    public MonitoringBlock(int monitoringSessionID, int[] channels, int blockIndex, int[][] frames) {
        this.monitoringSessionID = monitoringSessionID;
        this.channels = channels;
        this.blockIndex = blockIndex;
        this.frames = frames;
    }

    // Getters
    public int getMonitoringSessionID() {
        return monitoringSessionID;
    }

    public int[] getChannels() {
        return channels;
    }

    public int getBlockIndex() {
        return blockIndex;
    }

    public int[][] getFrames() {
        return frames;
    }
}
