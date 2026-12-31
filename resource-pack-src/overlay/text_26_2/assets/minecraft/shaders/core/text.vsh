#version 330

#if !defined(IS_GUI) && !defined(IS_SEE_THROUGH)
#define IN_WORLD
#moj_import <minecraft:fog.glsl>
#moj_import <minecraft:sample_lightmap.glsl>
#endif
#moj_import <minecraft:dynamictransforms.glsl>
#moj_import <minecraft:projection.glsl>

in vec3 Position;
in vec4 Color;
in vec2 UV0;
#ifdef IN_WORLD
in ivec2 UV2;
uniform sampler2D Sampler2;
out float sphericalVertexDistance;
out float cylindricalVertexDistance;
#endif

out vec4 vertexColor;
out vec2 texCoord0;

// text in the logo colour (or its shadow), at the place of the logo: moved to the right edge of the screen
vec3 place(vec3 at, vec3 tint, mat4 proj) {
    ivec3 rgb = ivec3(tint * 255.0 + 0.5);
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
#ifdef IS_GUI
    gl_Position = ProjMat * ModelViewMat * vec4(place(Position, Color.rgb, ProjMat), 1.0);
#else
    gl_Position = ProjMat * ModelViewMat * vec4(Position, 1.0);
#endif
    vertexColor = Color;
#ifdef IN_WORLD
    sphericalVertexDistance = fog_spherical_distance(Position);
    cylindricalVertexDistance = fog_cylindrical_distance(Position);
    vertexColor *= sample_lightmap(Sampler2, UV2);
#endif
    texCoord0 = UV0;
}
