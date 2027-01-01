import 'dart:io';

import 'package:flutter/foundation.dart';
import 'package:flutter/material.dart';
import 'package:mobile_scanner/mobile_scanner.dart';
import 'package:projected_m3/projected_m3.dart';

typedef QrCameraViewBuilder = Widget Function(
  BuildContext context,
  void Function(String rawValue) onDetected,
);

/// Modal sheet for scanning SovereignTV's pairing QR code via `mobile_scanner`
/// on Android/iOS, with a manual URI fallback for emulators and tests.
class QrScannerSheet extends StatefulWidget {
  const QrScannerSheet({
    super.key,
    this.cameraBuilder,
  });

  final QrCameraViewBuilder? cameraBuilder;

  static Future<String?> show(
    BuildContext context, {
    QrCameraViewBuilder? cameraBuilder,
  }) {
    return showModalBottomSheet<String>(
      context: context,
      isScrollControlled: true,
      useSafeArea: true,
      builder: (_) => QrScannerSheet(cameraBuilder: cameraBuilder),
    );
  }

  @override
  State<QrScannerSheet> createState() => _QrScannerSheetState();
}

class _QrScannerSheetState extends State<QrScannerSheet> {
  final TextEditingController _manualController = TextEditingController();
  bool _hasPopped = false;
  String? _statusError;

  bool get _supportsLiveCamera =>
      !kIsWeb && (Platform.isAndroid || Platform.isIOS);

  @override
  void dispose() {
    _manualController.dispose();
    super.dispose();
  }

  void _handleScannedValue(String rawValue) {
    final trimmed = rawValue.trim();
    if (trimmed.isEmpty || _hasPopped) return;
    if (!trimmed.startsWith('sovereigntv://pair')) {
      setState(() {
        _statusError = 'Scanned QR is not a SovereignTV pairing code.';
      });
      return;
    }
    _hasPopped = true;
    Navigator.of(context).pop(trimmed);
  }

  Widget _buildCameraPreview(BuildContext context) {
    if (widget.cameraBuilder != null) {
      return widget.cameraBuilder!(context, _handleScannedValue);
    }
    if (!_supportsLiveCamera) {
      return const Center(
        child: Padding(
          padding: EdgeInsets.all(16),
          child: Text(
            'Live camera scanning is available on Android and iOS devices.\n'
            'Use the manual URI input below on desktop or emulator.',
            textAlign: TextAlign.center,
          ),
        ),
      );
    }

    return MobileScanner(
      onDetect: (capture) {
        for (final barcode in capture.barcodes) {
          final value = barcode.rawValue;
          if (value != null && value.isNotEmpty) {
            _handleScannedValue(value);
            return;
          }
        }
      },
      errorBuilder: (context, error) => Center(
        child: Padding(
          padding: const EdgeInsets.all(16),
          child: Text(
            'Camera unavailable (${error.errorCode.name}). '
            'Paste the pairing URI below instead.',
            textAlign: TextAlign.center,
          ),
        ),
      ),
    );
  }

  @override
  Widget build(BuildContext context) {
    final bottomInset = MediaQuery.of(context).viewInsets.bottom;
    return Padding(
      padding: EdgeInsets.fromLTRB(20, 20, 20, 20 + bottomInset),
      child: Column(
        mainAxisSize: MainAxisSize.min,
        crossAxisAlignment: CrossAxisAlignment.stretch,
        children: [
          Row(
            children: [
              Expanded(
                child: Text(
                  'Scan SovereignTV Pairing QR',
                  style: Theme.of(context).textTheme.titleMedium,
                ),
              ),
              M3Button.text(
                onPressed: () => Navigator.of(context).pop(),
                semanticLabel: 'Close QR scanner',
                child: const Text('Close'),
              ),
            ],
          ),
          const SizedBox(height: 12),
          ClipRRect(
            borderRadius: BorderRadius.circular(12),
            child: SizedBox(
              height: 220,
              child: ColoredBox(
                color: Theme.of(context).colorScheme.surfaceContainerHighest,
                child: _buildCameraPreview(context),
              ),
            ),
          ),
          if (_statusError != null) ...[
            const SizedBox(height: 8),
            Text(
              _statusError!,
              style: Theme.of(context).textTheme.bodySmall?.copyWith(
                    color: Theme.of(context).colorScheme.error,
                  ),
            ),
          ],
          const SizedBox(height: 12),
          TextField(
            controller: _manualController,
            decoration: const InputDecoration(
              labelText: 'Manual fallback: sovereigntv://pair?... URI',
              border: OutlineInputBorder(),
            ),
            minLines: 1,
            maxLines: 2,
          ),
          const SizedBox(height: 12),
          M3Button.filled(
            onPressed: () => _handleScannedValue(_manualController.text),
            icon: const Icon(Icons.check),
            semanticLabel: 'Use pasted pairing URI',
            child: const Text('Use URI'),
          ),
        ],
      ),
    );
  }
}
