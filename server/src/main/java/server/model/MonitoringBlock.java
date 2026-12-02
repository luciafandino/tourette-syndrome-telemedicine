package server.model;

import java.util.Objects;

/**
 * This class represents one block of a monitoring recording received through a SUBMIT_MONITORING request.
 * A complete recording consists of 60 blocks of 1000 frames, corresponding to 10 minutes of acquisition at 100 Hz.
 * The block contains the monitoring session identifier, acquisition configuration, block position and raw samples.
 */
public class MonitoringBlock {
    private final int monitoringSessionID; // session to which the block belongs
    private final int samplingFrequencyInHz;
    private final int[] channelsToAcquire; // acquired channels: [0] (EMG), [1] (ECG) or [0, 1] (both)
    private final int blockIndex; // position of the block inside the recording: from 0 to 59
    private final int totalBlocks;
    private final int[][] frames; // the 1000 frames of the block. frames[i][c] is the raw value (0-1023) of channel c in frame i

    /**
     * Constructor of MonitoringBlock.
     * @param monitoringSessionID ID of the monitoring session (given by the database)
     * @param channelsToAcquire acquired channels
     * @param blockIndex position of the block inside the recording
     * @param frames the 1000 frames of the block
     */
    public MonitoringBlock(int monitoringSessionID, int samplingFrequencyInHz, int[] channelsToAcquire, int blockIndex,
                           int totalBlocks, int[][] frames) {
        this.monitoringSessionID = monitoringSessionID;
        this.samplingFrequencyInHz = samplingFrequencyInHz;
        this.channelsToAcquire = Objects.requireNonNull(channelsToAcquire);
        this.blockIndex = blockIndex;
        this.totalBlocks = totalBlocks;
        this.frames = Objects.requireNonNull(frames);;
    }

    // Getters
    public int getMonitoringSessionID() {
        return monitoringSessionID;
    }

    public int[] getChannelsToAcquire() {
        return channelsToAcquire;
    }

    public int getBlockIndex() {
        return blockIndex;
    }

    public int[][] getFrames() {
        return frames;
    }

    public int getSamplingFrequencyInHz() {
        return samplingFrequencyInHz;
    }

    public int getTotalBlocks() {
        return totalBlocks;
    }
}
