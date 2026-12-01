package com.turbotails.native2p;

import android.content.res.AssetManager;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Random;

public class GameWorld {

    public static final String[] RACER_IDS = {"fox", "panda", "frog", "penguin", "bunny", "koala"};
    public static final String[] RACER_NAMES = {"Blaze", "Bandit", "Rusty", "Pip", "Mimi", "Nibbles"};
    public static final int[] RACER_COLORS = {0xFF3B82FF, 0xFFFF3B47, 0xFFFFD633, 0xFFFF8A2A, 0xFFFF6FB5, 0xFFA05CFF};
    public static final float[] RACER_STEER_MUL = {1.0f, 0.9f, 0.6f, 1.0f, 0.65f, 0.7f};

    public static final String[] TRACK_IDS = {"beach", "jungle", "volcano", "sky"};
    public static final String[] TRACK_NAMES = {"CORAL COVE", "THUNDER TEMPLE", "MAGMA PEAK", "SKY CASTLE"};
    public static final int[] GP_POINTS = {15, 12, 10, 8, 6, 4};

    public enum State { TITLE, INTRO, RACE, PAUSED, DONE }
    public enum ItemType { NONE, CHILI, ROCKET, SHIELD, STAR, BOLT }

    public static class Kart {
        public int slot;            // 0..5
        public int racerIdx;        // 0..5
        public int playerIndex;     // 0 = P1, 1 = P2, -1 = AI
        public boolean isHuman() { return playerIndex >= 0; }

        public float x, y, z;
        public float vx, vy, vz;
        public float heading;
        public float speed;
        public float wheelSpin;
        public float steerVis;
        public float bank;
        public float trickRot;

        public boolean onGround = true;
        public boolean drifting = false;
        public int driftDir = 0;
        public float driftTime = 0f;
        public boolean wasDriftPressed = false;
        public boolean didTrick = false;

        public float boost = 0f;
        public float boostPow = 1f;
        public float starT = 0f;
        public float shieldT = 0f;
        public float spinT = 0f;
        public float shrinkT = 0f;
        public float invulnT = 0f;
        public float turbo = 1.5f;   // 0..3 bars
        public int coins = 0;
        public ItemType item = ItemType.NONE;

        public int trackIdx = 0;
        public float along = 0f;
        public float lat = 0f;
        public int lap = 1;
        public int maxGate = 0;     // 0..3 quarter checkpoints to validate lap
        public float progress = 0f;
        public int rank = 1;
        public boolean finished = false;
        public float finishTime = 0f;

        // AI personality
        public float aiTargetLat = 0f;
        public float aiSkill = 0.92f;
        public float aiItemCd = 2.0f;

        // Visual feedback toast per player
        public String toast = "";
        public float toastT = 0f;
        public float camBoost = 0f;
    }

    public static class CoinObj {
        public float x, y, z;
        public float respawnT = 0f;
    }

    public static class ItemBoxObj {
        public float x, y, z;
        public float respawnT = 0f;
    }

    public static class ActiveRocket {
        public int ownerSlot;
        public float x, y, z;
        public float heading;
        public int trackIdx;
        public float life = 7.5f;
    }

    public static class SceneryProp {
        public String model;
        public float x, y, z;
        public float rotY;
        public float scale;
    }

    public State state = State.TITLE;
    public boolean twoPlayer = false;
    public boolean grandPrix = false;
    public boolean splitTopBottom = true;
    public int trackCursor = 0; // 0..3
    public int gpRaceIndex = 0;
    public int[] gpScores = new int[6];

    public int p1Racer = 0;
    public int p2Racer = 1;

    public TrackData track;
    public final TrackData[] allTracks = new TrackData[4];
    public final List<Kart> karts = new ArrayList<>();
    public final List<Kart> ranked = new ArrayList<>();
    public final List<CoinObj> coins = new ArrayList<>();
    public final List<ItemBoxObj> boxes = new ArrayList<>();
    public final List<ActiveRocket> rockets = new ArrayList<>();
    public final List<SceneryProp> props = new ArrayList<>();

    public float worldTime = 0f;
    public float stateTime = 0f;
    public float raceTime = 0f;
    public int lastCountdown = 4;
    public float p1AccelHeld = 0f;
    public float p2AccelHeld = 0f;

    private final TrackData.LocateResult locTmp = new TrackData.LocateResult();
    private final Random rng = new Random();
    private final SoundEngine sound;

    public GameWorld(AssetManager assets, SoundEngine sound) throws IOException {
        this.sound = sound;
        for (int i = 0; i < 4; i++) {
            allTracks[i] = TrackData.load(assets, TRACK_IDS[i], TRACK_NAMES[i]);
        }
        setupTrack(0);
        setupTitleDemo();
    }

    public void setupTrack(int idx) {
        trackCursor = ((idx % 4) + 4) % 4;
        track = allTracks[trackCursor];
        buildTrackObjects();
    }

    private void buildTrackObjects() {
        coins.clear();
        boxes.clear();
        rockets.clear();
        props.clear();

        // Coins
        for (TrackData.CoinCluster cc : track.coinClusters) {
            for (int k = 0; k < cc.count; k++) {
                float d = (cc.dist + k * cc.step) % track.length;
                int ti = TrackData.wrapIdx(Math.round(d / track.seg), track.N);
                if (track.inGap(ti)) continue;
                float t = cc.count > 1 ? k / (float) (cc.count - 1) : 0f;
                float lat = cc.lat0 + (cc.lat1 - cc.lat0) * t;
                CoinObj c = new CoinObj();
                c.x = track.px[ti] + (-track.tz[ti]) * lat;
                c.y = track.py[ti] + 1.05f;
                c.z = track.pz[ti] + (track.tx[ti]) * lat;
                coins.add(c);
            }
        }

        // Item boxes (3 across each box station!)
        for (float bd : track.boxDists) {
            int ti = TrackData.wrapIdx(Math.round(bd / track.seg), track.N);
            if (track.inGap(ti)) continue;
            float rx = -track.tz[ti];
            float rz = track.tx[ti];
            float[] lats = {-4.5f, 0f, 4.5f};
            for (float lat : lats) {
                ItemBoxObj b = new ItemBoxObj();
                b.x = track.px[ti] + rx * lat;
                b.y = track.py[ti] + 1.3f;
                b.z = track.pz[ti] + rz * lat;
                boxes.add(b);
            }
        }

        // Start gantry at index 0
        addProp("gantry", track.px[0], track.py[0], track.pz[0],
                (float) Math.atan2(track.tx[0], track.tz[0]) + (float) Math.PI * 0.5f, 1.0f);

        // Grandstands near start/finish
        for (int sIdx : new int[]{track.N - 40, track.N - 18, 22}) {
            int ti = TrackData.wrapIdx(sIdx, track.N);
            float rx = -track.tz[ti], rz = track.tx[ti];
            float side = 1f;
            float h = (float) Math.atan2(track.tx[ti], track.tz[ti]);
            addProp("grandstand", track.px[ti] + rx * (track.wall[ti] + 9f) * side,
                    track.py[ti], track.pz[ti] + rz * (track.wall[ti] + 9f) * side,
                    h - (float) Math.PI * 0.5f, 1.0f);
        }

        // Tire barriers on sharp corners + themed scenery
        String[] themed = getThemedPropsForTrack(track.id);
        Random trng = new Random(track.id.hashCode());
        int step = Math.max(18, track.N / 64);
        for (int i = 10; i < track.N - 10; i += step) {
            if (track.inGap(i)) continue;
            float rx = -track.tz[i], rz = track.tx[i];
            float h = (float) Math.atan2(track.tx[i], track.tz[i]);
            float side = (trng.nextBoolean() ? 1f : -1f);
            float distOut = track.wall[i] + 5.5f + trng.nextFloat() * 12f;
            float px = track.px[i] + rx * distOut * side;
            float pz = track.pz[i] + rz * distOut * side;
            float py = track.noGround ? track.py[i] - 1.5f : Math.max(-1.0f, track.py[i] - 0.5f);
            String m = themed[trng.nextInt(themed.length)];
            float sc = "crystal".equals(m) ? 1.5f : "rock1".equals(m) ? 1.4f : 1.0f + trng.nextFloat() * 0.45f;
            addProp(m, px, py, pz, trng.nextFloat() * 6.28f, sc);
        }
    }

    private String[] getThemedPropsForTrack(String id) {
        switch (id) {
            case "jungle": return new String[]{"tree_green", "tree_green", "tikihead", "rock1", "tires"};
            case "volcano": return new String[]{"dragonhead", "crystal", "rock1", "tires"};
            case "sky": return new String[]{"tree_pink", "crystal", "trophy"};
            default: return new String[]{"palm1", "palm2", "tikihead", "tires"};
        }
    }

    private void addProp(String model, float x, float y, float z, float rotY, float scale) {
        SceneryProp sp = new SceneryProp();
        sp.model = model;
        sp.x = x; sp.y = y; sp.z = z;
        sp.rotY = rotY; sp.scale = scale;
        props.add(sp);
    }

    public void setupTitleDemo() {
        state = State.TITLE;
        stateTime = 0f;
        spawnKartsForTitle();
        sound.playMusic("title");
    }

    private void spawnKartsForTitle() {
        karts.clear();
        ranked.clear();
        for (int i = 0; i < 6; i++) {
            Kart k = new Kart();
            k.slot = i;
            k.racerIdx = i;
            k.playerIndex = -1;
            int idx = TrackData.wrapIdx(track.N - 6 - i * 4, track.N);
            float lat = (i % 2 == 0 ? -2.6f : 2.6f);
            placeKartAt(k, idx, lat);
            k.speed = 18f;
            k.aiSkill = 0.88f + i * 0.02f;
            k.aiTargetLat = lat;
            karts.add(k);
            ranked.add(k);
        }
    }

    public void startRace(boolean twoP, boolean isGp, int trackIdx) {
        this.twoPlayer = twoP;
        this.grandPrix = isGp;
        if (!isGp) gpRaceIndex = 0;
        if (isGp && gpRaceIndex == 0) Arrays.fill(gpScores, 0);

        setupTrack(trackIdx);
        karts.clear();
        ranked.clear();

        // Build roster: slot 0 = P1, slot 1 = P2 (if 2P), remaining = AI
        List<Integer> remaining = new ArrayList<>();
        for (int r = 0; r < 6; r++) {
            if (r == p1Racer) continue;
            if (twoPlayer && r == p2Racer) continue;
            remaining.add(r);
        }

        int totalRacers = 6;
        int idxAi = 0;
        for (int s = 0; s < totalRacers; s++) {
            Kart k = new Kart();
            k.slot = s;
            if (s == 0) {
                k.playerIndex = 0;
                k.racerIdx = p1Racer;
            } else if (twoPlayer && s == 1) {
                k.playerIndex = 1;
                k.racerIdx = p2Racer;
            } else {
                k.playerIndex = -1;
                k.racerIdx = remaining.get(idxAi++);
            }
            // Place grid behind start line (humans in front row or back row - front row is fun!)
            int row = s / 2;
            int col = s % 2;
            int startSeg = TrackData.wrapIdx(track.N - 5 - row * 6, track.N);
            float lat = (col == 0 ? -2.8f : 2.8f);
            placeKartAt(k, startSeg, lat);
            k.aiSkill = 0.87f + (s % 4) * 0.032f;
            k.aiTargetLat = (rng.nextFloat() - 0.5f) * 6f;
            karts.add(k);
            ranked.add(k);
        }

        // Reset coins & boxes
        for (CoinObj c : coins) c.respawnT = 0f;
        for (ItemBoxObj b : boxes) b.respawnT = 0f;

        state = State.INTRO;
        stateTime = 0f;
        raceTime = 0f;
        lastCountdown = 4;
        p1AccelHeld = 0f;
        p2AccelHeld = 0f;
        sound.playMusic(track.id);
    }

    private void placeKartAt(Kart k, int idx, float lat) {
        k.trackIdx = idx;
        float rx = -track.tz[idx];
        float rz = track.tx[idx];
        k.x = track.px[idx] + rx * lat;
        k.y = track.py[idx];
        k.z = track.pz[idx] + rz * lat;
        k.heading = (float) Math.atan2(track.tx[idx], track.tz[idx]);
        k.vx = k.vy = k.vz = 0f;
        k.speed = 0f;
        k.lat = lat;
        k.lap = 1;
        k.maxGate = 0;
        k.finished = false;
        k.progress = -((track.N - idx) / (float) track.N);
        if (idx < track.N / 2) k.progress = idx / (float) track.N;
    }

    public Kart getPlayerKart(int playerIdx) {
        for (Kart k : karts) {
            if (k.playerIndex == playerIdx) return k;
        }
        return karts.isEmpty() ? null : karts.get(0);
    }

    public void update(float dt, InputManager input) {
        dt = Math.min(dt, 0.05f);
        worldTime += dt;
        stateTime += dt;

        if (state == State.PAUSED) return;

        if (state == State.TITLE) {
            for (Kart k : karts) {
                updateAiInput(k, dt, tmpIn);
                stepKart(k, tmpIn, dt, true);
            }
            sortStandings();
            return;
        }

        if (state == State.INTRO) {
            Kart p1 = getPlayerKart(0);
            if (input.p1.accel) p1AccelHeld += dt;
            else p1AccelHeld = Math.max(0f, p1AccelHeld - dt * 2f);

            if (twoPlayer && input.p2.accel) p2AccelHeld += dt;
            else p2AccelHeld = Math.max(0f, p2AccelHeld - dt * 2f);

            int count = 3 - (int) Math.floor(stateTime / 0.9f);
            if (stateTime < 0.35f) count = 4;
            if (count != lastCountdown && count <= 3 && count >= 0) {
                lastCountdown = count;
                if (count > 0) {
                    sound.playSfx(sound.sfxCount);
                } else {
                    sound.playSfx(sound.sfxGo);
                    state = State.RACE;
                    stateTime = 0f;
                    // Rocket start check!
                    if (p1 != null && p1AccelHeld > 0.6f && p1AccelHeld < 2.6f) {
                        p1.boost = 1.6f; p1.boostPow = 1.38f;
                        showKartToast(p1, "ROCKET START!");
                    }
                    if (twoPlayer) {
                        Kart p2 = getPlayerKart(1);
                        if (p2 != null && p2AccelHeld > 0.6f && p2AccelHeld < 2.6f) {
                            p2.boost = 1.6f; p2.boostPow = 1.38f;
                            showKartToast(p2, "ROCKET START!");
                        }
                    }
                    // Give AI slight varied launch
                    for (Kart k : karts) {
                        if (!k.isHuman()) {
                            k.boost = 0.4f + rng.nextFloat() * 0.7f;
                            k.boostPow = 1.25f;
                        }
                    }
                }
            }
            return;
        }

        if (state == State.RACE || state == State.DONE) {
            if (state == State.RACE) raceTime += dt;

            for (Kart k : karts) {
                if (k.toastT > 0f) k.toastT = Math.max(0f, k.toastT - dt);
                InputManager.KartInput ki;
                if (k.playerIndex == 0 && !k.finished && state == State.RACE) {
                    ki = input.p1;
                } else if (k.playerIndex == 1 && !k.finished && state == State.RACE) {
                    ki = input.p2;
                } else {
                    updateAiInput(k, dt, tmpIn);
                    ki = tmpIn;
                }
                stepKart(k, ki, dt, state == State.RACE);
                ki.turboPressed = false;
                ki.itemPressed = false;
            }

            resolveKartCollisions();
            updatePickups(dt);
            updateRockets(dt);
            sortStandings();

            // Check finish condition
            if (state == State.RACE) {
                Kart p1 = getPlayerKart(0);
                Kart p2 = twoPlayer ? getPlayerKart(1) : null;
                boolean allHumansDone = (p1 == null || p1.finished) && (!twoPlayer || p2 == null || p2.finished);
                if (allHumansDone) {
                    // Finish remaining AI with estimated times
                    for (Kart k : karts) {
                        if (!k.finished) {
                            k.finished = true;
                            float rem = Math.max(0.05f, 3.0f - k.progress);
                            k.finishTime = raceTime + rem * 42f;
                        }
                    }
                    sortStandings();
                    if (grandPrix) {
                        for (int r = 0; r < ranked.size(); r++) {
                            gpScores[ranked.get(r).slot] += GP_POINTS[Math.min(r, GP_POINTS.length - 1)];
                        }
                    }
                    state = State.DONE;
                    stateTime = 0f;
                    sound.playSfx(sound.sfxFinish);
                }
            }
        }
    }

    private final InputManager.KartInput tmpIn = new InputManager.KartInput();

    private void updateAiInput(Kart k, float dt, InputManager.KartInput out) {
        out.accel = true;
        out.brake = false;
        out.turboPressed = false;
        out.itemPressed = false;
        out.drift = false;

        int lookAhead = TrackData.wrapIdx(k.trackIdx + 12, track.N);
        float rx = -track.tz[lookAhead], rz = track.tx[lookAhead];
        float targetX = track.px[lookAhead] + rx * k.aiTargetLat;
        float targetZ = track.pz[lookAhead] + rz * k.aiTargetLat;

        float desiredH = (float) Math.atan2(targetX - k.x, targetZ - k.z);
        float diff = wrapAngle(desiredH - k.heading);
        out.steer = Math.max(-1f, Math.min(1f, diff * 2.4f));

        if (Math.abs(diff) > 0.35f && k.speed > 20f) {
            out.drift = true;
        }
        if (k.turbo >= 1.2f && Math.abs(diff) < 0.25f && rng.nextFloat() < dt * 0.4f) {
            out.turboPressed = true;
        }
        if (k.item != ItemType.NONE) {
            k.aiItemCd -= dt;
            if (k.aiItemCd <= 0f) {
                out.itemPressed = true;
                k.aiItemCd = 2.5f + rng.nextFloat() * 3.0f;
            }
        }
        if (rng.nextFloat() < dt * 0.35f) {
            k.aiTargetLat = (rng.nextFloat() - 0.5f) * (track.wall[k.trackIdx] * 1.1f);
        }
    }

    private void stepKart(Kart k, InputManager.KartInput ki, float dt, boolean trackProgress) {
        if (k.boost > 0f) k.boost = Math.max(0f, k.boost - dt);
        if (k.starT > 0f) k.starT = Math.max(0f, k.starT - dt);
        if (k.shieldT > 0f) k.shieldT = Math.max(0f, k.shieldT - dt);
        if (k.spinT > 0f) k.spinT = Math.max(0f, k.spinT - dt);
        if (k.shrinkT > 0f) k.shrinkT = Math.max(0f, k.shrinkT - dt);
        if (k.invulnT > 0f) k.invulnT = Math.max(0f, k.invulnT - dt);

        if (k.trickRot > 0f) {
            k.trickRot = Math.max(0f, k.trickRot - dt * 11f);
        }

        // Handle Turbo trigger
        if (ki.turboPressed && k.turbo >= 1.0f && k.spinT <= 0f) {
            k.turbo -= 1.0f;
            k.boost = Math.max(k.boost, 1.35f);
            k.boostPow = Math.max(k.boostPow, 1.35f);
            if (k.isHuman()) {
                sound.playSfx(sound.sfxBoost);
                showKartToast(k, "TURBO!");
            }
        }

        // Handle Item use
        if (ki.itemPressed && k.item != ItemType.NONE && k.spinT <= 0f) {
            useItem(k);
        }

        // Top speed & acceleration
        float baseMax = k.isHuman() ? 34.5f : (33.5f * k.aiSkill);
        baseMax += Math.min(k.coins, 10) * 0.35f;
        if (k.starT > 0f) baseMax *= 1.32f;
        else if (k.boost > 0f) baseMax *= k.boostPow;
        if (k.shrinkT > 0f) baseMax *= 0.68f;
        if (k.spinT > 0f) baseMax *= 0.25f;

        float accelRate = (k.boost > 0f || k.starT > 0f) ? 48f : 26f;
        if (ki.accel && k.spinT <= 0f) {
            k.speed += (baseMax - k.speed) * Math.min(1f, dt * (accelRate / 30f));
        } else if (ki.brake) {
            k.speed = Math.max(-10f, k.speed - 36f * dt);
        } else {
            k.speed *= Math.max(0f, 1f - 1.6f * dt);
        }

        // Drift & Hop logic
        boolean driftNow = ki.drift && k.spinT <= 0f;
        if (driftNow && !k.wasDriftPressed) {
            if (k.onGround && k.speed > 10f) {
                k.vy = 4.6f; // Hop!
                k.onGround = false;
                k.didTrick = false;
                if (Math.abs(ki.steer) > 0.15f) {
                    k.drifting = true;
                    k.driftDir = ki.steer > 0 ? 1 : -1;
                    k.driftTime = 0f;
                }
            } else if (!k.onGround && !k.didTrick) {
                k.didTrick = true;
                k.trickRot = (float) (Math.PI * 2.0);
                k.turbo = Math.min(3f, k.turbo + 0.5f);
                if (k.isHuman()) showKartToast(k, "AIR TRICK!");
            }
        }
        if (k.drifting) {
            if (driftNow && k.speed > 12f) {
                k.driftTime += dt;
                if (k.onGround) {
                    k.turbo = Math.min(3f, k.turbo + dt * 0.35f);
                }
            } else {
                // Release mini-turbo!
                if (k.driftTime > 1.3f) {
                    k.boost = Math.max(k.boost, 1.15f);
                    k.boostPow = Math.max(k.boostPow, 1.28f);
                    if (k.isHuman()) sound.playSfx(sound.sfxBoost);
                } else if (k.driftTime > 0.55f) {
                    k.boost = Math.max(k.boost, 0.7f);
                    k.boostPow = Math.max(k.boostPow, 1.20f);
                }
                k.drifting = false;
                k.driftTime = 0f;
            }
        }
        k.wasDriftPressed = driftNow;

        // Steering
        float steerRate = k.drifting ? 2.15f : 1.75f;
        float steerInput = ki.steer;
        if (k.drifting) {
            steerInput = k.driftDir * 0.65f + ki.steer * 0.55f;
        }
        float speedFactor = Math.min(1f, Math.abs(k.speed) / 10f);
        if (k.spinT > 0f) {
            k.heading += dt * 14f;
        } else {
            k.heading += steerInput * steerRate * speedFactor * dt;
        }
        k.steerVis += (ki.steer - k.steerVis) * Math.min(1f, dt * 12f);
        k.bank += (steerInput * 0.16f - k.bank) * Math.min(1f, dt * 8f);
        k.camBoost += ((k.boost > 0f || k.starT > 0f ? 1f : 0f) - k.camBoost) * Math.min(1f, dt * 6f);

        // Move forward
        float fx = (float) Math.sin(k.heading);
        float fz = (float) Math.cos(k.heading);
        k.x += fx * k.speed * dt;
        k.z += fz * k.speed * dt;
        k.wheelSpin += k.speed * dt * 1.8f;

        // Locate on track
        track.locate(k.x, k.z, k.trackIdx, locTmp);
        int prevIdx = k.trackIdx;
        k.trackIdx = locTmp.i;
        k.lat = locTmp.lat;

        // Off-road slowdown & wall clamp
        float halfWall = track.wall[k.trackIdx];
        if (Math.abs(k.lat) > halfWall - 0.8f) {
            float sign = Math.signum(k.lat);
            float clamp = halfWall - 0.8f;
            float rx = -track.tz[k.trackIdx];
            float rz = track.tx[k.trackIdx];
            k.x = track.px[k.trackIdx] + rx * (sign * clamp) + track.tx[k.trackIdx] * locTmp.along;
            k.z = track.pz[k.trackIdx] + rz * (sign * clamp) + track.tz[k.trackIdx] * locTmp.along;
            k.lat = sign * clamp;
            k.speed *= 0.96f;
        }

        // Ground height & gravity
        boolean overGap = track.inGap(k.trackIdx);
        float groundY = overGap ? -18f : locTmp.y;

        if (!k.onGround || k.y > groundY + 0.18f || overGap) {
            k.vy -= 26f * dt;
            k.y += k.vy * dt;
            if (k.y <= groundY) {
                k.y = groundY;
                if (k.didTrick) {
                    k.boost = Math.max(k.boost, 0.95f);
                    k.boostPow = Math.max(k.boostPow, 1.32f);
                    k.didTrick = false;
                    if (k.isHuman()) sound.playSfx(sound.sfxBoost);
                }
                k.vy = 0f;
                k.onGround = true;
            }
            // Fell into gap -> respawn ahead!
            if (k.y < locTmp.y - 9f) {
                int exitIdx = track.gapExit(k.trackIdx);
                placeKartAt(k, exitIdx, 0f);
                k.speed = 14f;
                k.invulnT = 1.5f;
                if (k.isHuman()) showKartToast(k, "RESPAWN!");
            }
        } else {
            k.y = groundY;
            k.vy = 0f;
            k.onGround = true;
        }

        // Boost pads & Ramps
        for (TrackData.PadSpec ps : track.pads) {
            float dx = k.x - ps.x;
            float dz = k.z - ps.z;
            if (dx * dx + dz * dz < (ps.isRamp ? 18f : 11f) && Math.abs(k.y - ps.y) < 2.2f) {
                if (ps.isRamp && k.onGround) {
                    k.vy = 11.8f;
                    k.onGround = false;
                    k.didTrick = false;
                    k.boost = Math.max(k.boost, 1.1f);
                    k.boostPow = Math.max(k.boostPow, 1.30f);
                    if (k.isHuman()) sound.playSfx(sound.sfxBoost);
                } else if (!ps.isRamp && k.boost < 0.8f) {
                    k.boost = 1.1f;
                    k.boostPow = 1.35f;
                    if (k.isHuman()) sound.playSfx(sound.sfxBoost);
                }
            }
        }

        // Lap & checkpoint tracking
        if (trackProgress && !k.finished) {
            int gate = (k.trackIdx * 4) / track.N; // 0, 1, 2, 3
            if (gate == k.maxGate + 1) {
                k.maxGate = gate;
            }
            if (prevIdx > track.N * 0.75f && k.trackIdx < track.N * 0.25f && k.maxGate >= 2) {
                k.lap++;
                k.maxGate = 0;
                if (k.lap > 3) {
                    k.lap = 3;
                    k.finished = true;
                    k.finishTime = raceTime;
                    if (k.isHuman()) {
                        sound.playSfx(sound.sfxLap);
                        showKartToast(k, "FINISH!");
                    }
                } else if (k.isHuman()) {
                    sound.playSfx(sound.sfxLap);
                    showKartToast(k, k.lap == 3 ? "FINAL LAP!" : ("LAP " + k.lap + " / 3"));
                }
            }
            float frac = k.trackIdx / (float) track.N;
            if (k.lap == 1 && k.maxGate == 0 && k.trackIdx > track.N * 0.75f) {
                k.progress = frac - 1.0f;
            } else {
                k.progress = (k.lap - 1) + frac;
            }
            if (k.finished) k.progress = 3.0f + (1000f - k.finishTime) * 0.001f;
        }
    }

    private void useItem(Kart k) {
        ItemType it = k.item;
        k.item = ItemType.NONE;
        switch (it) {
            case CHILI:
                k.boost = 1.8f;
                k.boostPow = 1.42f;
                if (k.isHuman()) {
                    sound.playSfx(sound.sfxBoost);
                    showKartToast(k, "TURBO CHILI!");
                }
                break;
            case SHIELD:
                k.shieldT = 7.5f;
                if (k.isHuman()) {
                    sound.playSfx(sound.sfxItem);
                    showKartToast(k, "SHIELD!");
                }
                break;
            case STAR:
                k.starT = 6.5f;
                if (k.isHuman()) {
                    sound.playSfx(sound.sfxBoost);
                    showKartToast(k, "STAR POWER!");
                }
                break;
            case ROCKET:
                ActiveRocket r = new ActiveRocket();
                r.ownerSlot = k.slot;
                r.x = k.x + (float) Math.sin(k.heading) * 2.5f;
                r.y = k.y + 0.85f;
                r.z = k.z + (float) Math.cos(k.heading) * 2.5f;
                r.heading = k.heading;
                r.trackIdx = k.trackIdx;
                rockets.add(r);
                if (k.isHuman()) {
                    sound.playSfx(sound.sfxItem);
                    showKartToast(k, "ROCKET FIRED!");
                }
                break;
            case BOLT:
                if (k.isHuman()) {
                    sound.playSfx(sound.sfxHit);
                    showKartToast(k, "LIGHTNING STRIKE!");
                }
                for (Kart other : karts) {
                    if (other != k && other.starT <= 0f && other.shieldT <= 0f) {
                        other.shrinkT = 4.2f;
                        other.speed *= 0.6f;
                        if (other.isHuman()) showKartToast(other, "ZAPPED!");
                    }
                }
                break;
            default:
                break;
        }
    }

    private void resolveKartCollisions() {
        for (int i = 0; i < karts.size(); i++) {
            Kart a = karts.get(i);
            for (int j = i + 1; j < karts.size(); j++) {
                Kart b = karts.get(j);
                float dx = b.x - a.x;
                float dz = b.z - a.z;
                float d2 = dx * dx + dz * dz;
                if (d2 < 3.6f && Math.abs(a.y - b.y) < 1.8f) {
                    float d = Math.max(0.05f, (float) Math.sqrt(d2));
                    float push = (1.9f - d) * 0.5f;
                    float nx = dx / d, nz = dz / d;
                    a.x -= nx * push; a.z -= nz * push;
                    b.x += nx * push; b.z += nz * push;
                    if (a.starT > 0f && b.starT <= 0f && b.invulnT <= 0f) {
                        b.spinT = 1.0f; b.invulnT = 1.5f;
                    } else if (b.starT > 0f && a.starT <= 0f && a.invulnT <= 0f) {
                        a.spinT = 1.0f; a.invulnT = 1.5f;
                    }
                }
            }
        }
    }

    private void updatePickups(float dt) {
        for (CoinObj c : coins) {
            if (c.respawnT > 0f) {
                c.respawnT = Math.max(0f, c.respawnT - dt);
                continue;
            }
            for (Kart k : karts) {
                float dx = k.x - c.x, dy = k.y + 0.8f - c.y, dz = k.z - c.z;
                if (dx * dx + dy * dy + dz * dz < 4.5f) {
                    c.respawnT = 14f;
                    k.coins = Math.min(99, k.coins + 1);
                    k.turbo = Math.min(3f, k.turbo + 0.35f);
                    if (k.isHuman()) sound.playSfx(sound.sfxCoin);
                    break;
                }
            }
        }

        for (ItemBoxObj b : boxes) {
            if (b.respawnT > 0f) {
                b.respawnT = Math.max(0f, b.respawnT - dt);
                continue;
            }
            for (Kart k : karts) {
                float dx = k.x - b.x, dy = k.y + 0.8f - b.y, dz = k.z - b.z;
                if (dx * dx + dy * dy + dz * dz < 5.5f) {
                    b.respawnT = 4.5f;
                    if (k.item == ItemType.NONE) {
                        k.item = pickRandomItem(k.rank);
                        if (k.isHuman()) {
                            sound.playSfx(sound.sfxItem);
                            showKartToast(k, "GOT " + k.item.name() + "!");
                        }
                    }
                    break;
                }
            }
        }
    }

    private ItemType pickRandomItem(int rank) {
        int r = rng.nextInt(100);
        if (rank <= 2) {
            if (r < 35) return ItemType.SHIELD;
            if (r < 70) return ItemType.CHILI;
            return ItemType.ROCKET;
        } else if (rank <= 4) {
            if (r < 30) return ItemType.ROCKET;
            if (r < 65) return ItemType.CHILI;
            if (r < 85) return ItemType.SHIELD;
            return ItemType.STAR;
        } else {
            if (r < 30) return ItemType.STAR;
            if (r < 55) return ItemType.BOLT;
            if (r < 80) return ItemType.ROCKET;
            return ItemType.CHILI;
        }
    }

    private void updateRockets(float dt) {
        for (int i = rockets.size() - 1; i >= 0; i--) {
            ActiveRocket r = rockets.get(i);
            r.life -= dt;
            if (r.life <= 0f) {
                rockets.remove(i);
                continue;
            }
            // Follow spline ahead + home toward closest kart ahead
            int ahead = TrackData.wrapIdx(r.trackIdx + 10, track.N);
            float tx = track.px[ahead], tz = track.pz[ahead];
            float bestD2 = 1600f;
            for (Kart k : karts) {
                if (k.slot == r.ownerSlot) continue;
                float dx = k.x - r.x, dz = k.z - r.z;
                float d2 = dx * dx + dz * dz;
                if (d2 < bestD2) {
                    bestD2 = d2;
                    tx = k.x;
                    tz = k.z;
                }
            }
            float want = (float) Math.atan2(tx - r.x, tz - r.z);
            float diff = wrapAngle(want - r.heading);
            r.heading += Math.max(-4.5f * dt, Math.min(4.5f * dt, diff));
            float spd = 56f;
            r.x += (float) Math.sin(r.heading) * spd * dt;
            r.z += (float) Math.cos(r.heading) * spd * dt;
            track.locate(r.x, r.z, r.trackIdx, locTmp);
            r.trackIdx = locTmp.i;
            r.y = locTmp.y + 0.9f;

            boolean hit = false;
            for (Kart k : karts) {
                if (k.slot == r.ownerSlot && r.life > 6.9f) continue;
                float dx = k.x - r.x, dz = k.z - r.z;
                if (dx * dx + dz * dz < 4.5f && Math.abs(k.y + 0.7f - r.y) < 2.2f) {
                    hit = true;
                    if (k.shieldT > 0f) {
                        k.shieldT = 0f;
                        if (k.isHuman()) showKartToast(k, "SHIELD BLOCKED!");
                    } else if (k.starT <= 0f && k.invulnT <= 0f) {
                        k.spinT = 1.25f;
                        k.speed *= 0.35f;
                        k.invulnT = 1.8f;
                        if (k.isHuman()) {
                            sound.playSfx(sound.sfxHit);
                            showKartToast(k, "HIT!");
                        }
                    }
                    break;
                }
            }
            if (hit) rockets.remove(i);
        }
    }

    private void sortStandings() {
        ranked.sort(new Comparator<Kart>() {
            @Override
            public int compare(Kart a, Kart b) {
                if (a.finished && b.finished) return Float.compare(a.finishTime, b.finishTime);
                if (a.finished) return -1;
                if (b.finished) return 1;
                return Float.compare(b.progress, a.progress);
            }
        });
        for (int i = 0; i < ranked.size(); i++) {
            ranked.get(i).rank = i + 1;
        }
    }

    private void showKartToast(Kart k, String msg) {
        k.toast = msg;
        k.toastT = 1.5f;
    }

    private static float wrapAngle(float a) {
        while (a > Math.PI) a -= (float) (2.0 * Math.PI);
        while (a < -Math.PI) a += (float) (2.0 * Math.PI);
        return a;
    }
}
