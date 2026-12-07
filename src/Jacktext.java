import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import processing.data.JSONArray;
import processing.data.JSONObject;
import java.awt.Point;
import java.util.concurrent.ThreadLocalRandom;

public class Jacktext extends BasicContextList {

    /**
     * Store whether the context is currently active for this lap, or suspended.
     */
    private boolean suspended;

    protected float t_start;
    protected float t_lick_start;
    protected float t;
    protected float rate_func;
    protected JSONArray taus;
    protected ArrayList<Float> tauBlock;
    protected int nextTauIndex;
    protected int currentTauIndex;
    protected float tau;
    protected float r0;
    protected float V0;
    protected float Vr;
    protected float event_time;
    protected float c_vol;
    protected float lambda0;
    protected String reward_start;
    protected int reward_pin;
    protected int reward_duration;
    protected float lick_window;
    protected float t_last_lick;
    
    protected int sensor;
    protected int sensor_count;
    protected int reward_count;
    protected boolean count_stops;

    protected TreadmillController tc;
    /**
     * The color of the context on the display when it is suspended.
     */
    protected int[] display_color_suspended;

    public Jacktext(JSONObject context_info, float track_length, String comm_id, int sensor, TreadmillController tc) {
        super(context_info, track_length, comm_id);

        this.suspended = false;
        this.t_start = -1;
        this.t_lick_start = -1;
        this.t = -1;
        // this.p_reward = -1f;
        this.sensor = sensor;
        this.reward_count = 0;
        this.event_time = -1;

        this.count_stops = context_info.getBoolean("count_stops", false);
        this.tc = tc;
        this.t_last_lick = 0;

        JSONObject rate_params = context_info.getJSONObject("rate_params");
        this.taus = rate_params.getJSONArray("tau");
        if (this.taus.size() != 3) {
            throw new IllegalArgumentException(
                "Jacktext rate_params.tau must contain exactly three values");
        }
        this.tauBlock = new ArrayList<Float>();
        this.nextTauIndex = 0;
        this.currentTauIndex = -1;
        
        this.r0 = rate_params.getFloat("r0", 2.5f);
        this.V0 = rate_params.getFloat("V0", 0.1f);
        this.Vr = rate_params.getFloat("Vr", 2f);
        // this.o = rate_params.getFloat("o", 0.0f);
        this.lambda0 = this.r0 / this.V0;
        this.c_vol = 0;

        this.reward_pin = context_info.getInt("reward_pin");
        this.reward_duration = context_info.getInt("reward_duration");
        this.reward_start = tc.open_valve_json(reward_pin, reward_duration).toString();

        this.lick_window = context_info.getFloat("lick_window", 2f);
    }

    public void sendCreateMessages() {
        super.sendCreateMessages();
        JSONObject reward = tc.setup_valve_json(this.reward_pin);
        this.comm.sendMessage(reward.toString());
    }

    public void reset() {
        super.reset();
    }

    public void end() {
        this.t_start = -1;
        this.t_lick_start = -1;
        this.event_time = -1;
        this.c_vol = 0;
        this.reward_count = 0;
        this.currentTauIndex = -1;
        this.reset();
        super.end();
    }

    public void trialStart(JSONObject[] msg_buffer) {
        this.refillTauBlock();
        super.trialStart(msg_buffer);
    }

    public void stop(float time, JSONObject[] msg_buffer) {
        if (this.count_stops) {
            this.tc.increment_trial();
        }
        this.currentTauIndex = -1;
        super.stop(time, msg_buffer);
    }

    public float expRNG(float rate) {
        return - ((float) Math.log(1 - ThreadLocalRandom.current().nextFloat())) / rate;
    }


    private void refillTauBlock() {
        this.tauBlock.clear();
        this.tauBlock.add(this.taus.getFloat(0));
        this.tauBlock.add(this.taus.getFloat(0));
        this.tauBlock.add(this.taus.getFloat(1));
        this.tauBlock.add(this.taus.getFloat(1));
        this.tauBlock.add(this.taus.getFloat(1));
        this.tauBlock.add(this.taus.getFloat(1));
        this.tauBlock.add(this.taus.getFloat(2));
        this.tauBlock.add(this.taus.getFloat(2));
        Collections.shuffle(this.tauBlock);
        this.nextTauIndex = 0;
        this.currentTauIndex = -1;
    }

    public float drawTau() {
        if (this.nextTauIndex >= this.tauBlock.size()) {
            this.refillTauBlock();
        }

        this.currentTauIndex = this.nextTauIndex;
        this.nextTauIndex++;
        return this.tauBlock.get(this.currentTauIndex);
    }

    public ArrayList<Float> getTauBlock() {
        return this.tauBlock;
    }

    public int getCurrentTauIndex() {
        return this.currentTauIndex;
    }
    /**
     * @return An array of 3 integers, representing the red, green, and blue pixels (in the order)
     *         used to display the wrapped ContextList's currently active context.
     */
    //public int[] displayColor() {
    //    return this.displayColor();
    //}

    /**
     *
     * @return The string representing the current status of the contexts.
     */
    //public String getStatus() {
    //    if this.status()
    //    return Float.toString(this.p_reward);
    //}


    /**
     * Check the state of the list as well as the contexts contained in this
     * and decide if they should be activated or not. Send the start/stop messages
     * as necessary. this method gets called for each cycle of the event loop
     * when a trial is started.
     *
     * @param position current position along the track
     * @param time time (in seconds) since the start of the trial
     * @param lap current lap number since the start of the trial
     * @param lick_count ?
     * @param sensor_counts ?
     * @param msg_buffer a Java array of type String to buffer and send messages
     *                   to be logged in the .tdml file being written for
     *                   this trial. Messages should be placed in index 0 of the
     *                   message buffer and must be JSON-formatted strings.
     * @return           ?
     */
    public boolean check(Point position, float time, int lap, int lick_count,
                         HashMap<Integer, Integer> sensor_counts, JSONObject[] msg_buffer) {

        // If the context list is not suspended call the check method for the default ContextList
        // behavior.


        
        int active_idx = this.activeIdx();
        
        boolean entered = super.check(position, time, lap, lick_count,
                                       sensor_counts, msg_buffer);

        boolean licked = sensor_counts.get(this.sensor) != this.sensor_count;
        boolean lick_off = (time - this.t_last_lick) > this.lick_window;

        if (entered) {
            // int block = ((lap - 1) / this.block_len) + 1;
            //     if (block % 2 == 0) {
            //         tau = this.tauS;
            //     }
            
            // START TRIAL
            if ((licked) && (t_lick_start == -1)){
                this.tc.increment_trial();
                this.tau = drawTau();

                this.log_json.getJSONObject("context").setFloat("tau", tau);
                this.log_json.getJSONObject("context").setInt("lap", lap);
                msg_buffer[0] = this.log_json;


                this.t_lick_start = time;
                this.sendMessage(this.reward_start);
                this.sensor_count = sensor_counts.get(this.sensor);
                this.reward_count++;
                this.status = "tau: " + this.tau
                    + " | rewards: " + this.reward_count;
                return true;
            }
            
            if (this.t_lick_start == -1) {
                return false; // Don't compute rewards until first lick
            }

            // Reward function
            this.t = time - this.t_lick_start;
            this.rate_func = this.lambda0 * (float) Math.exp(-this.t / tau);
            if (this.event_time == -1) {
                float dt = (float) expRNG(this.rate_func);
                this.event_time = this.t + dt;
            }
            else if (this.t > this.event_time) {
                float dt = (float) expRNG(this.rate_func);
                this.c_vol = this.c_vol + this.V0;
                this.event_time = this.t + dt;
            }
            
            if (licked && (this.c_vol >= this.Vr)) {
                this.c_vol = 0;
                this.sendMessage(this.reward_start);
                this.reward_count++;
                this.status = "tau: " + this.tau
                    + " | rewards: " + this.reward_count;
            } 
            
            this.sensor_count = sensor_counts.get(this.sensor);
            return true;
        }

        // if licked and left patch, disable context
        if ((t_lick_start != -1) && (!entered)) {
                this.t_start = -1;
                this.t_lick_start = -1;
                this.event_time = -1;
                this.c_vol = 0;
                this.reward_count = 0;
                this.status = "waiting";
                this.currentTauIndex = -1;
                if (active_idx >= 0) {
                    this.getContext(active_idx).disable();
                }                
                return false;
            } 
        this.sensor_count = sensor_counts.get(this.sensor);
        return false;
        
    }
}
