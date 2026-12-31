"""Generate tiny VRM 0/1 GLB fixtures for JNI and renderer integration tests.
No downloaded/user model assets are required. Run with an explicit output directory.
"""
import argparse
import json
import struct
import zlib
from pathlib import Path


def png_rgba(width, height, pixels):
    def chunk(kind, data):
        return struct.pack('>I', len(data)) + kind + data + struct.pack('>I', zlib.crc32(kind + data))
    scanlines = b''.join(b'\0' + pixels[y * width * 4:(y + 1) * width * 4] for y in range(height))
    return b'\x89PNG\r\n\x1a\n' + chunk(b'IHDR', struct.pack('>IIBBBBB', width, height, 8, 6, 0, 0, 0)) + chunk(b'IDAT', zlib.compress(scanlines)) + chunk(b'IEND', b'')


def fixture(version):
    binary = bytearray()
    views, accessors = [], []

    def data(payload):
        while len(binary) % 4:
            binary.append(0)
        index = len(views)
        views.append({'buffer': 0, 'byteOffset': len(binary), 'byteLength': len(payload)})
        binary.extend(payload)
        return index

    def floats(values, kind, count, bounds=None):
        view = data(struct.pack('<' + 'f' * len(values), *values))
        index = len(accessors)
        accessors.append({'bufferView': view, 'componentType': 5126, 'count': count, 'type': kind})
        if bounds:
            accessors[-1].update(min=bounds[0], max=bounds[1])
        return index

    positions = floats([0, 0, 0, 1, 0, 0, 0, 1, 0], 'VEC3', 3, ([0, 0, 0], [1, 1, 0]))
    uv0 = floats([0, 0, 1, 0, 0, 1], 'VEC2', 3)
    uv1 = floats([0.25, 0.75, 0.5, 0.25, 0.75, 0.5], 'VEC2', 3)
    color = floats([1, 0.5, 0.25, 0.75] * 3, 'VEC4', 3)
    image = data(png_rgba(2, 2, bytes([255, 0, 0, 255, 0, 255, 0, 0, 0, 0, 255, 128, 255, 255, 255, 255])))
    materials = [{
        'name': 'fixture_material', 'alphaMode': 'MASK', 'alphaCutoff': 0.6,
        'pbrMetallicRoughness': {'baseColorFactor': [0.8, 0.6, 0.4, 0.75], 'baseColorTexture': {'index': 0}},
        'emissiveFactor': [0.25, 0.5, 0.75], 'emissiveTexture': {'index': 1, 'texCoord': 1},
        'extensions': {'KHR_materials_emissive_strength': {'emissiveStrength': 2},
                       'VRMC_materials_mtoon': {'specVersion': '1.0', 'shadeColorFactor': [0.1, 0.2, 0.3],
                            'outlineWidthMode': 'worldCoordinates', 'outlineWidthFactor': 0.002,
                            'uvAnimationScrollXSpeedFactor': 0.1}}
    }]
    if version == 1:
        extensions = {'VRMC_vrm': {'specVersion': '1.0', 'humanoid': {'humanBones': {}}, 'expressions': {'custom': {
            'glow': {'materialColorBinds': [{'material': 0, 'type': 'emissionColor', 'targetValue': [1, 0.25, 0.5]}]},
            'uv': {'textureTransformBinds': [{'material': 0, 'scale': [2, 1], 'offset': [0.25, 0.5]}]}
        }}}}
        required = ['VRMC_vrm', 'VRMC_materials_mtoon', 'KHR_materials_emissive_strength']
    else:
        materials[0]['extensions'].pop('VRMC_materials_mtoon')
        extensions = {'VRM': {'specVersion': '0.0', 'humanoid': {'humanBones': []}, 'materialProperties': [{
            'name': 'fixture_material', 'shader': 'VRM/MToon', 'renderQueue': 3001,
            'floatProperties': {'_BlendMode': 3, '_CullMode': 0, '_ShadeToony': 0.9, '_OutlineWidthMode': 1, '_OutlineWidth': 0.2},
            'vectorProperties': {'_Color': [0.5, 0.75, 1, 0.75], '_EmissionColor': [0.25, 0.5, 2], '_MainTex': [0.1, 0.2, 0.5, 0.75]},
            'textureProperties': {'_MainTex': 0, '_EmissionMap': 1, '_ShadeTexture': 0}
        }], 'blendShapeMaster': {'blendShapeGroups': [
            {'name': 'glow', 'materialValues': [{'materialName': 'fixture_material', 'propertyName': '_EmissionColor', 'targetValue': [1, 0.25, 0.5, 1]}]},
            {'name': 'uv', 'materialValues': [{'materialName': 'fixture_material', 'propertyName': '_MainTex_ST', 'targetValue': [2, 1, 0.25, 0.5]}]}
        ]}}}
        required = ['VRM', 'KHR_materials_emissive_strength']
    root = {'asset': {'version': '2.0'}, 'extensionsUsed': required, 'extensionsRequired': required,
            'extensions': extensions, 'nodes': [{'mesh': 0}], 'scenes': [{'nodes': [0]}], 'scene': 0,
            'meshes': [{'primitives': [{'attributes': {'POSITION': positions, 'TEXCOORD_0': uv0, 'TEXCOORD_1': uv1, 'COLOR_0': color}, 'material': 0},
                                       {'attributes': {'POSITION': positions}}]}],
            'materials': materials, 'textures': [{'source': 0, 'sampler': 0}, {'source': 0, 'sampler': 1}],
            'samplers': [{'wrapS': 33071, 'wrapT': 33648, 'minFilter': 9728, 'magFilter': 9728}, {'wrapS': 10497, 'wrapT': 10497}],
            'images': [{'bufferView': image, 'mimeType': 'image/png'}], 'buffers': [{'byteLength': len(binary)}],
            'bufferViews': views, 'accessors': accessors}
    document = json.dumps(root, separators=(',', ':')).encode()
    document += b' ' * (-len(document) % 4)
    binary += b'\0' * (-len(binary) % 4)
    total = 12 + 8 + len(document) + 8 + len(binary)
    return struct.pack('<IIIII', 0x46546C67, 2, total, len(document), 0x4E4F534A) + document + struct.pack('<II', len(binary), 0x004E4942) + binary


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument('output', type=Path)
    args = parser.parse_args()
    args.output.mkdir(parents=True, exist_ok=True)
    for version in (0, 1):
        path = args.output / f'material-vrm{version}.vrm'
        path.write_bytes(fixture(version))
        print(path.resolve())


if __name__ == '__main__':
    main()
