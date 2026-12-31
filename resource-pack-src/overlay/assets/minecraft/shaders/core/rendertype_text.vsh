#version 150

in vec3 Position;
in vec4 Color;
in vec2 UV0;
in ivec2 UV2;

uniform sampler2D Sampler2;
uniform mat4 ModelViewMat;
uniform mat4 ProjMat;
uniform mat3 IViewRotMat;
uniform int FogShape;

out float vertexDistance;
out vec4 vertexColor;
out vec2 texCoord0;

// text in the logo colour (or its shadow), at the place of the logo: moved to the right edge of the screen
vec3 place(vec3 at, vec3 tint, mat4 proj) {
    ivec3 rgb = ivec3(tint * 255.0 + 0.5);
    // the shadow of the recharge bar under the crosshair, which has none in the real game
    if (proj[3][3] == 1.0 && all(lessThanEqual(abs(rgb - ivec3(61, 61, 62)), ivec3(1)))
            && abs(at.x - 1.0 / proj[0][0]) < 14.0 && abs(at.y + 1.0 / proj[1][1] - 14.0) < 16.0) {
        return vec3(-9999.0);
    }
    if (proj[3][3] != 1.0 || rgb != ivec3(254, 250, 246) && any(greaterThan(abs(rgb - ivec3(63, 62, 61)), ivec3(1)))) {
        return at;
    }
    float width = 2.0 / proj[0][0];
    float middle = float(int(ceil(width - 0.001)) / 2);
    if (abs(at.x - middle - 185.0) > 30.0) {
        return at;
    }
    return vec3(at.x + width - middle - 213.0, at.yz);
}

void main() {
    gl_Position = ProjMat * ModelViewMat * vec4(place(Position, Color.rgb, ProjMat), 1.0);

    // only 1.18.2 - 1.20.4 have this matrix
    vec3 seen = IViewRotMat[0] == vec3(0.0) && IViewRotMat[1] == vec3(0.0) ? Position : IViewRotMat * Position;
    if (FogShape == 0) {
        vertexDistance = length((ModelViewMat * vec4(seen, 1.0)).xyz);
    } else {
        vertexDistance = max(length((ModelViewMat * vec4(seen.x, 0.0, seen.z, 1.0)).xyz),
                             length((ModelViewMat * vec4(0.0, seen.y, 0.0, 1.0)).xyz));
    }
    vertexColor = Color * texelFetch(Sampler2, UV2 / 16, 0);
    texCoord0 = UV0;
}
