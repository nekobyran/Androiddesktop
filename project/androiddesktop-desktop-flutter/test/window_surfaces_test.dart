import 'package:flutter/material.dart';
import 'package:flutter_design/flutter_design.dart';
import 'package:flutter_test/flutter_test.dart';

void main() {
  test('acrylic window keeps the scrim translucent and content opaque', () {
    final theme = AppTheme.create(
      seedColor: const Color(0xFF6750A4),
      brightness: Brightness.dark,
      transparentWindow: true,
    );
    final surfaces = theme.extension<AppSurfaceHierarchy>()!;
    final materials = theme.extension<AppMaterialSurfaceTokens>()!;

    expect(theme.scaffoldBackgroundColor, Colors.transparent);
    expect(materials.micaSurface.a, lessThan(1));
    expect(materials.acrylicOverlay.a, lessThan(1));
    expect(materials.elevatedSurface.a, 1);
    expect(surfaces.overlaySurface.a, 1);
    expect(surfaces.overlaySurfaceHigh.a, 1);
    expect(theme.inputDecorationTheme.fillColor!.a, 1);
  });

  test('opaque platforms keep the previous surface hierarchy', () {
    final theme = AppTheme.create(
      seedColor: const Color(0xFF6750A4),
      brightness: Brightness.light,
    );
    final materials = theme.extension<AppMaterialSurfaceTokens>()!;

    expect(materials.micaSurface.a, 1);
    expect(materials.acrylicOverlay.a, 1);
    expect(materials.elevatedSurface.a, 1);
  });
}
