import 'package:flutter/material.dart';
import 'package:projected_m3/projected_m3.dart';

import 'paired_tv_store.dart';
import 'smart_home_models.dart';

/// LAN Home Assistant bridge settings + Quick Voice Actions card.
class SmartHomeCard extends StatefulWidget {
  const SmartHomeCard({
    super.key,
    required this.activeTv,
    required this.config,
    required this.isBusy,
    required this.statusMessage,
    required this.errorMessage,
    required this.onRefresh,
    required this.onSaveConfig,
    required this.onVoiceCommand,
  });

  final PairedTv? activeTv;
  final SmartHomeConfig config;
  final bool isBusy;
  final String? statusMessage;
  final String? errorMessage;
  final VoidCallback onRefresh;
  final Future<bool> Function(SmartHomeConfig config, String? accessToken)
      onSaveConfig;
  final void Function(String command) onVoiceCommand;

  @override
  State<SmartHomeCard> createState() => _SmartHomeCardState();
}

class _SmartHomeCardState extends State<SmartHomeCard> {
  late bool _enabled;
  late final TextEditingController _baseUrlCtrl;
  late final TextEditingController _tokenCtrl;
  late final TextEditingController _thermostatCtrl;
  late final TextEditingController _camerasCtrl;

  @override
  void initState() {
    super.initState();
    _enabled = widget.config.enabled;
    _baseUrlCtrl = TextEditingController(text: widget.config.baseUrl);
    _tokenCtrl = TextEditingController();
    _thermostatCtrl =
        TextEditingController(text: widget.config.thermostatEntity);
    _camerasCtrl =
        TextEditingController(text: widget.config.cameraEntities.join(', '));
  }

  @override
  void didUpdateWidget(covariant SmartHomeCard oldWidget) {
    super.didUpdateWidget(oldWidget);
    if (oldWidget.config != widget.config) {
      _enabled = widget.config.enabled;
      _baseUrlCtrl.text = widget.config.baseUrl;
      _thermostatCtrl.text = widget.config.thermostatEntity;
      _camerasCtrl.text = widget.config.cameraEntities.join(', ');
    }
  }

  @override
  void dispose() {
    _baseUrlCtrl.dispose();
    _tokenCtrl.dispose();
    _thermostatCtrl.dispose();
    _camerasCtrl.dispose();
    super.dispose();
  }

  Future<void> _submit() async {
    final cameras = _camerasCtrl.text
        .split(',')
        .map((e) => e.trim())
        .where((e) => e.isNotEmpty)
        .toList(growable: false);
    final next = SmartHomeConfig(
      enabled: _enabled,
      baseUrl: _baseUrlCtrl.text.trim(),
      tokenConfigured: widget.config.tokenConfigured,
      thermostatEntity: _thermostatCtrl.text.trim(),
      cameraEntities: cameras,
    );
    final rawToken = _tokenCtrl.text.trim();
    final ok = await widget.onSaveConfig(next, rawToken.isEmpty ? null : rawToken);
    if (ok && mounted) _tokenCtrl.clear();
  }

  Widget _buildHeader(BuildContext context, bool paired) => Row(
        children: [
          Expanded(
            child: Text(
              'Home Assistant & Voice (LAN)',
              style: Theme.of(context).textTheme.titleMedium,
            ),
          ),
          M3Switch(
            value: _enabled,
            onChanged: widget.isBusy ? null : (v) => setState(() => _enabled = v),
            semanticLabel: 'Enable LAN Home Assistant bridge',
          ),
        ],
      );

  List<Widget> _buildFields(BuildContext context) => [
        TextField(
          controller: _baseUrlCtrl,
          decoration: const InputDecoration(
            labelText: 'LAN Base URL (e.g. http://homeassistant.local:8123)',
            border: OutlineInputBorder(),
          ),
        ),
        const SizedBox(height: 10),
        TextField(
          controller: _tokenCtrl,
          obscureText: true,
          decoration: InputDecoration(
            labelText: 'Long-Lived Access Token',
            helperText: widget.config.tokenConfigured
                ? 'Token configured on TV (leave blank to keep)'
                : 'Stored locally on TV only — never echoed back',
            border: const OutlineInputBorder(),
          ),
        ),
        const SizedBox(height: 10),
        TextField(
          controller: _thermostatCtrl,
          decoration: const InputDecoration(
            labelText: 'Thermostat Entity ID (e.g. climate.living_room)',
            border: OutlineInputBorder(),
          ),
        ),
        const SizedBox(height: 10),
        TextField(
          controller: _camerasCtrl,
          decoration: const InputDecoration(
            labelText: 'Camera Entities (comma-separated)',
            border: OutlineInputBorder(),
          ),
        ),
      ];

  Widget _buildVoiceActions(bool disabled) => Wrap(
        spacing: 8,
        runSpacing: 8,
        children: [
          M3Button.tonal(
            onPressed: disabled ? null : () => widget.onVoiceCommand('lock_tv'),
            icon: const Icon(Icons.lock_outline),
            semanticLabel: 'Voice command lock TV',
            child: const Text('Lock TV'),
          ),
          M3Button.tonal(
            onPressed: disabled
                ? null
                : () => widget.onVoiceCommand('start_guest_mode'),
            icon: const Icon(Icons.shield_outlined),
            semanticLabel: 'Voice command start Guest Mode',
            child: const Text('Guest Mode'),
          ),
          M3Button.tonal(
            onPressed: disabled
                ? null
                : () => widget.onVoiceCommand('show_dashboard'),
            icon: const Icon(Icons.dashboard_outlined),
            semanticLabel: 'Voice command float Family Dashboard',
            child: const Text('Float Dashboard'),
          ),
        ],
      );

  @override
  Widget build(BuildContext context) {
    final paired = widget.activeTv != null;
    final disabled = !paired || widget.isBusy;
    final feedback = widget.errorMessage ?? widget.statusMessage;
    return Card(
      child: Padding(
        padding: const EdgeInsets.all(16),
        child: Column(
          crossAxisAlignment: CrossAxisAlignment.start,
          children: [
            _buildHeader(context, paired),
            if (feedback != null) ...[
              const SizedBox(height: 6),
              Text(
                feedback,
                style: Theme.of(context).textTheme.bodySmall?.copyWith(
                      color: widget.errorMessage != null
                          ? Theme.of(context).colorScheme.error
                          : null,
                    ),
              ),
            ],
            const SizedBox(height: 12),
            ..._buildFields(context),
            const SizedBox(height: 12),
            Wrap(
              spacing: 8,
              runSpacing: 8,
              children: [
                M3Button.filled(
                  onPressed: widget.isBusy ? null : _submit,
                  icon: const Icon(Icons.save_outlined),
                  semanticLabel: 'Save Smart Home configuration',
                  child: Text(widget.isBusy ? 'Saving…' : 'Save'),
                ),
                M3Button.outlined(
                  onPressed: disabled ? null : widget.onRefresh,
                  icon: const Icon(Icons.refresh),
                  semanticLabel: 'Refresh Smart Home configuration',
                  child: const Text('Refresh'),
                ),
              ],
            ),
            const Divider(height: 24),
            Text(
              'Quick Voice Actions',
              style: Theme.of(context).textTheme.titleSmall,
            ),
            const SizedBox(height: 8),
            _buildVoiceActions(disabled),
          ],
        ),
      ),
    );
  }
}
