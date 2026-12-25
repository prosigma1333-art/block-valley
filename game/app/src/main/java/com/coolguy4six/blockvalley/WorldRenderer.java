package com.coolguy4six.blockvalley;
import android.opengl.GLES20;
import android.opengl.GLSurfaceView;
import android.opengl.Matrix;
import java.io.File;
import java.io.IOException;
import java.nio.*;
import java.util.*;
import javax.microedition.khronos.egl.EGLConfig;
import javax.microedition.khronos.opengles.GL10;

/** Runs the game and draws the world on the GL thread. */
class WorldRenderer implements GLSurfaceView.Renderer {
    private static final int VIEW = 4;
    // direction, light x10, corners (top-left first, clockwise)
    private static final int[][] FACES = {
        {1,0,0, 6, 1,1,1, 1,1,0, 1,0,0, 1,0,1}, {-1,0,0, 6, 0,1,0, 0,1,1, 0,0,1, 0,0,0},
        {0,0,1, 8, 0,1,1, 1,1,1, 1,0,1, 0,0,1}, {0,0,-1, 8, 1,1,0, 0,1,0, 0,0,0, 1,0,0},
        {0,1,0, 10, 0,1,0, 1,1,0, 1,1,1, 0,1,1}, {0,-1,0, 5, 0,0,1, 1,0,1, 1,0,0, 0,0,0}};
    private static final int[] CORNERS = {0, 1, 2, 0, 2, 3};
    final Game game;
    final File save;
    volatile float stickX, stickY;
    volatile float keyX, keyY;
    volatile boolean jump, jumpKey, paused;
    private final Map<Long, int[]> meshes = new HashMap<>(); // {buffer, vertex count}
    private final float[] proj = new float[16], view = new float[16], mvp = new float[16];
    private final float[] verts = new float[16 * 16 * Game.H * 6 * 6 * 6 / 2];
    private int program, texture, aPos, aUv, aLight, uMvp, uEye, uSky;
    private long last;
    private float sinceSave, clock;
    private int handBuffer, skin, sleeve;
    private final float[] model = new float[16];

    WorldRenderer(Game game, File save) { this.game = game; this.save = save;
        skin = flatTile(0xffd9a07a);
        sleeve = flatTile(0xff2f8f9d);
    }

    private int flatTile(int color) {
        int[] px = new int[256];
        for (int i = 0; i < 256; i++) px[i] = color - (i * 7 % 5) * 0x030303;
        return game.addTile(px);
    }

    void saveNow() {
        try { game.save(save); } catch (IOException e) { game.note = "Could not save"; }
    }

    @Override public void onSurfaceCreated(GL10 gl, EGLConfig config) {
        program = GLES20.glCreateProgram();
        GLES20.glAttachShader(program, shader(GLES20.GL_VERTEX_SHADER,
            "uniform mat4 m; uniform vec3 eye; attribute vec3 p; attribute vec2 t; attribute float l;"
            + "varying vec2 uv; varying float light; varying float fog;"
            + "void main(){ uv=t; light=l; fog=clamp((distance(p,eye)-44.0)/20.0,0.0,1.0); gl_Position=m*vec4(p,1.0); }"));
        GLES20.glAttachShader(program, shader(GLES20.GL_FRAGMENT_SHADER,
            "\n#ifdef GL_FRAGMENT_PRECISION_HIGH\nprecision highp float;\n#else\nprecision mediump float;\n#endif\n uniform sampler2D s; uniform vec3 sky; varying vec2 uv; varying float light; varying float fog;"
            + "void main(){ vec4 c=texture2D(s,uv); gl_FragColor=vec4(mix(c.rgb*light,sky,fog),1.0); }"));
        GLES20.glLinkProgram(program);
        aPos = GLES20.glGetAttribLocation(program, "p");
        aUv = GLES20.glGetAttribLocation(program, "t");
        aLight = GLES20.glGetAttribLocation(program, "l");
        uMvp = GLES20.glGetUniformLocation(program, "m");
        uEye = GLES20.glGetUniformLocation(program, "eye");
        uSky = GLES20.glGetUniformLocation(program, "sky");
        int[] id = new int[1];
        GLES20.glGenTextures(1, id, 0);
        texture = id[0];
        GLES20.glGenBuffers(1, id, 0);
        handBuffer = id[0];
        meshes.clear(); // old buffers died with the old context
        game.atlasDirty = true;
        last = System.nanoTime();
    }

    private static int shader(int type, String code) {
        int s = GLES20.glCreateShader(type);
        GLES20.glShaderSource(s, code);
        GLES20.glCompileShader(s);
        return s;
    }

    @Override public void onSurfaceChanged(GL10 gl, int w, int h) {
        GLES20.glViewport(0, 0, w, h);
        Matrix.perspectiveM(proj, 0, 75, (float) w / Math.max(h, 1), 0.05f, 200);
    }

    @Override public void onDrawFrame(GL10 gl) {
        long now = System.nanoTime();
        float dt = Math.min((now - last) / 1e9f, 0.05f);
        last = now;
        if (!paused) game.update(dt, stickX + keyX, stickY + keyY, jump || jumpKey);
        if ((sinceSave += dt) > 10) { sinceSave = 0; saveNow(); }
        if (game.atlasDirty) upload();
        if (game.rebuildAll) {
            game.dirtyChunks.addAll(meshes.keySet());
            game.rebuildAll = false;
        }
        stream();

        float r = (game.sky >> 16 & 255) / 255f, g = (game.sky >> 8 & 255) / 255f, b = (game.sky & 255) / 255f;
        GLES20.glClearColor(r, g, b, 1);
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT | GLES20.GL_DEPTH_BUFFER_BIT);
        GLES20.glEnable(GLES20.GL_DEPTH_TEST);
        GLES20.glEnable(GLES20.GL_CULL_FACE);
        GLES20.glFrontFace(GLES20.GL_CW);
        Matrix.setIdentityM(view, 0);
        Matrix.rotateM(view, 0, (float) -Math.toDegrees(game.pitch), 1, 0, 0);
        Matrix.rotateM(view, 0, (float) -Math.toDegrees(game.yaw), 0, 1, 0);
        Matrix.translateM(view, 0, -game.x, -(game.y + 1.62f + game.bob()), -game.z);
        Matrix.multiplyMM(mvp, 0, proj, 0, view, 0);
        GLES20.glUseProgram(program);
        GLES20.glUniformMatrix4fv(uMvp, 1, false, mvp, 0);
        GLES20.glUniform3f(uEye, game.x, game.y + 1.62f, game.z);
        GLES20.glUniform3f(uSky, r, g, b);
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, texture);
        for (Map.Entry<Long, int[]> e : meshes.entrySet()) {
            int[] m = e.getValue();
            if (m[1] == 0 || !visible((int) (e.getKey() >> 32), (int) e.getKey().longValue())) continue;
            GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, m[0]);
            attribute(aPos, 3, 0);
            attribute(aUv, 2, 12);
            attribute(aLight, 1, 20);
            GLES20.glDrawArrays(GLES20.GL_TRIANGLES, 0, m[1]);
        }
        clock += dt;
        drawHand();
    }

    /** First-person arm and held block, drawn in front of the world. */
    private void drawHand() {
        GLES20.glClear(GLES20.GL_DEPTH_BUFFER_BIT);
        GLES20.glUniform3f(uEye, 0, 0, 0);
        float s = (float) Math.sin(Math.PI * (1 - game.swing)); // out and back
        float bop = game.bob() * 0.8f + (float) Math.sin(clock * 2) * 0.008f;
        Matrix.setIdentityM(model, 0);
        Matrix.translateM(model, 0, -0.22f * s, bop - 0.05f * s, -0.15f * s);
        Matrix.translateM(model, 0, 0.75f, -0.65f, -0.7f); // swing around the elbow
        Matrix.rotateM(model, 0, -40 * s, 1, 0, 0);
        Matrix.translateM(model, 0, -0.75f, 0.65f, 0.7f);
        float[] arm = model.clone();
        Matrix.translateM(arm, 0, 0.75f, -0.58f, -0.95f);
        Matrix.rotateM(arm, 0, 20, 0, 1, 0);
        Matrix.rotateM(arm, 0, 25, 1, 0, 0);
        box(arm, 0, 0, 0.17f, 0.19f, 0.19f, 0.36f, sleeve, sleeve, sleeve, 1);
        box(arm, 0, 0, -0.18f, 0.17f, 0.17f, 0.34f, skin, skin, skin, 1);
        int slot = game.inventory.selected, id = game.inventory.id[slot];
        if (game.inventory.count[slot] == 0 || id <= 0) return;
        Block b = game.blocks.get(id);
        float[] held = model.clone();
        Matrix.translateM(held, 0, 0.61f, -0.33f, -1.2f);
        Matrix.rotateM(held, 0, 8, 1, 0, 0);
        Matrix.rotateM(held, 0, 38, 0, 1, 0);
        box(held, 0, 0, 0, 0.26f, 0.26f, 0.26f, b.top, b.side, b.bottom, b.glows ? 0 : 1);
    }

    /** A textured box; shade 0 means fully lit. */
    private void box(float[] m, float x, float y, float z, float w, float h, float d, int top, int side, int bottom, int shade) {
        int n = 0;
        for (int[] f : FACES) {
            int tile = f[1] > 0 ? top : f[1] < 0 ? bottom : side;
            float u = (tile % 16) / 16f, v = (tile / 16) / 16f, e = 0.5f / 1024, s = 1 / 16f;
            for (int i : CORNERS) {
                verts[n++] = x + (f[4 + i * 3] - 0.5f) * w;
                verts[n++] = y + (f[5 + i * 3] - 0.5f) * h;
                verts[n++] = z + (f[6 + i * 3] - 0.5f) * d;
                verts[n++] = i == 1 || i == 2 ? u + s - e : u + e;
                verts[n++] = i >= 2 ? v + s - e : v + e;
                verts[n++] = shade == 0 ? 1 : f[3] / 10f;
            }
        }
        Matrix.multiplyMM(mvp, 0, proj, 0, m, 0);
        GLES20.glUniformMatrix4fv(uMvp, 1, false, mvp, 0);
        FloatBuffer data = ByteBuffer.allocateDirect(n * 4).order(ByteOrder.nativeOrder()).asFloatBuffer();
        data.put(verts, 0, n).position(0);
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, handBuffer);
        GLES20.glBufferData(GLES20.GL_ARRAY_BUFFER, n * 4, data, GLES20.GL_DYNAMIC_DRAW);
        attribute(aPos, 3, 0);
        attribute(aUv, 2, 12);
        attribute(aLight, 1, 20);
        GLES20.glDrawArrays(GLES20.GL_TRIANGLES, 0, n / 6);
    }

    private void attribute(int a, int size, int offset) {
        GLES20.glEnableVertexAttribArray(a);
        GLES20.glVertexAttribPointer(a, size, GLES20.GL_FLOAT, false, 24, offset);
    }

    private void upload() {
        IntBuffer b = ByteBuffer.allocateDirect(1024 * 1024 * 4).order(ByteOrder.LITTLE_ENDIAN).asIntBuffer();
        for (int c : game.atlas) b.put(c & 0xff00ff00 | (c >> 16 & 255) | (c & 255) << 16); // ARGB to RGBA bytes
        b.position(0);
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, texture);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_NEAREST_MIPMAP_NEAREST);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_NEAREST);
        GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA, 1024, 1024, 0, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, b);
        GLES20.glGenerateMipmap(GLES20.GL_TEXTURE_2D); // less shimmer and faster far away
        game.atlasDirty = false;
    }

    /** True if any corner range of the chunk can be on screen. */
    private boolean visible(int cx, int cz) {
        int[] outside = new int[5];
        for (int i = 0; i < 8; i++) {
            float x = (cx + (i & 1)) * 16, y = (i >> 1 & 1) * Game.H, z = (cz + (i >> 2)) * 16;
            float px = mvp[0] * x + mvp[4] * y + mvp[8] * z + mvp[12];
            float py = mvp[1] * x + mvp[5] * y + mvp[9] * z + mvp[13];
            float w = mvp[3] * x + mvp[7] * y + mvp[11] * z + mvp[15];
            if (px < -w) outside[0]++;
            if (px > w) outside[1]++;
            if (py < -w) outside[2]++;
            if (py > w) outside[3]++;
            if (w < 0) outside[4]++;
        }
        for (int n : outside) if (n == 8) return false;
        return true;
    }

    /** Rebuild edited chunks, then load the nearest missing one. */
    private void stream() {
        int cx = (int) Math.floor(game.x) >> 4, cz = (int) Math.floor(game.z) >> 4;
        Iterator<Map.Entry<Long, int[]>> it = meshes.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<Long, int[]> e = it.next();
            int x = (int) (e.getKey() >> 32), z = (int) e.getKey().longValue();
            if (Math.max(Math.abs(x - cx), Math.abs(z - cz)) > VIEW + 1) {
                GLES20.glDeleteBuffers(1, e.getValue(), 0);
                it.remove();
            } else if (game.dirtyChunks.contains(e.getKey())) build(x, z, e.getValue());
        }
        game.dirtyChunks.clear();
        for (int ring = 0; ring <= VIEW; ring++)
            for (int x = cx - ring; x <= cx + ring; x++)
                for (int z = cz - ring; z <= cz + ring; z++)
                    if (!meshes.containsKey(Game.key(x, z))) {
                        int[] m = new int[2];
                        GLES20.glGenBuffers(1, m, 0);
                        build(x, z, m);
                        meshes.put(Game.key(x, z), m);
                        return;
                    }
    }

    private void build(int cx, int cz, int[] mesh) {
        int n = 0;
        byte[] own = game.chunk(cx, cz), east = game.chunk(cx + 1, cz), west = game.chunk(cx - 1, cz),
            south = game.chunk(cx, cz + 1), north = game.chunk(cx, cz - 1);
        for (int cell = 0; cell < own.length; cell++) {
            int id = own[cell] & 255;
            if (id == 0) continue;
            int lx = cell & 15, lz = cell >> 4 & 15, y = cell >> 8, x = cx * 16 + lx, z = cz * 16 + lz;
            Block block = game.blocks.get(id);
            for (int[] f : FACES) {
                int nx = lx + f[0], ny = y + f[1], nz = lz + f[2];
                if (ny < 0 || n + 36 > verts.length) continue;
                byte[] other = nx > 15 ? east : nx < 0 ? west : nz > 15 ? south : nz < 0 ? north : own;
                if (ny < Game.H && other[(nx & 15) + 16 * ((nz & 15) + 16 * ny)] != 0) continue;
                int tile = f[1] > 0 ? block.top : f[1] < 0 ? block.bottom : block.side;
                float u = (tile % 16) / 16f, v = (tile / 16) / 16f, e = 0.5f / 1024, s = 1 / 16f;
                float light = block.glows ? 1 : f[3] / 10f;
                for (int i : CORNERS) {
                    verts[n++] = x + f[4 + i * 3];
                    verts[n++] = y + f[5 + i * 3];
                    verts[n++] = z + f[6 + i * 3];
                    verts[n++] = i == 1 || i == 2 ? u + s - e : u + e;
                    verts[n++] = i >= 2 ? v + s - e : v + e;
                    verts[n++] = light;
                }
            }
        }
        FloatBuffer data = ByteBuffer.allocateDirect(n * 4).order(ByteOrder.nativeOrder()).asFloatBuffer();
        data.put(verts, 0, n).position(0);
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, mesh[0]);
        GLES20.glBufferData(GLES20.GL_ARRAY_BUFFER, n * 4, data, GLES20.GL_STATIC_DRAW);
        mesh[1] = n / 6;
    }
}
