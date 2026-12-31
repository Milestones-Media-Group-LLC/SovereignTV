import 'package:flutter/material.dart';
import 'package:projected_m3/projected_m3.dart';

/// Card for configuring or rotating the TV's salted Admin PIN over pinned mTLS.
class AdminPinCard extends StatefulWidget {
  const AdminPinCard({
    super.key,
    required this.isSaving,
    required this.statusMessage,
    required this.errorMessage,
    required this.onSubmitPin,
  });

  final bool isSaving;
  final String? statusMessage;
  final String? errorMessage;
  final Future<bool> Function(String newPin, String? currentPin) onSubmitPin;

  @override
  State<AdminPinCard> createState() => _AdminPinCardState();
}

class _AdminPinCardState extends State<AdminPinCard> {
  final _currentPinController = TextEditingController();
  final _newPinController = TextEditingController();
  String? _localValidationError;

  @override
  void dispose() {
    _currentPinController.dispose();
    _newPinController.dispose();
    super.dispose();
  }

  Future<void> _submit() async {
    final newPin = _newPinController.text.trim();
    final currentPin = _currentPinController.text.trim();

    if (!RegExp(r'^\d{4,8}$').hasMatch(newPin)) {
      setState(() {
        _localValidationError = 'Admin PIN must be 4 to 8 digits.';
      });
      return;
    }

    setState(() => _localValidationError = null);
    final ok = await widget.onSubmitPin(
      newPin,
      currentPin.isEmpty ? null : currentPin,
    );
    if (ok && mounted) {
      _currentPinController.clear();
      _newPinController.clear();
    }
  }

  @override
  Widget build(BuildContext context) {
    final error = _localValidationError ?? widget.errorMessage;
    return Card(
      child: Padding(
        padding: const EdgeInsets.all(16),
        child: Column(
          crossAxisAlignment: CrossAxisAlignment.start,
          children: [
            Text(
              'Admin PIN (Profile-Switch Guard)',
              style: Theme.of(context).textTheme.titleMedium,
            ),
            const SizedBox(height: 6),
            Text(
              'Set a 4–8 digit Admin PIN on your TV (stored salted with PBKDF2). '
              'Enter the current PIN only when rotating an existing PIN.',
              style: Theme.of(context).textTheme.bodySmall,
            ),
            const SizedBox(height: 12),
            TextField(
              controller: _newPinController,
              obscureText: true,
              keyboardType: TextInputType.number,
              maxLength: 8,
              decoration: const InputDecoration(
                labelText: 'New Admin PIN (4–8 digits)',
                border: OutlineInputBorder(),
                counterText: '',
              ),
            ),
            const SizedBox(height: 10),
            TextField(
              controller: _currentPinController,
              obscureText: true,
              keyboardType: TextInputType.number,
              maxLength: 8,
              decoration: const InputDecoration(
                labelText: 'Current Admin PIN (required when rotating)',
                border: OutlineInputBorder(),
                counterText: '',
              ),
            ),
            if (error != null) ...[
              const SizedBox(height: 8),
              Text(
                error,
                style: Theme.of(context).textTheme.bodySmall?.copyWith(
                      color: Theme.of(context).colorScheme.error,
                    ),
              ),
            ] else if (widget.statusMessage != null) ...[
              const SizedBox(height: 8),
              Text(
                widget.statusMessage!,
                style: Theme.of(context).textTheme.bodySmall,
              ),
            ],
            const SizedBox(height: 12),
            M3Button.filled(
              onPressed: widget.isSaving ? null : _submit,
              icon: const Icon(Icons.pin_outlined),
              semanticLabel: 'Save Admin PIN to TV',
              child: Text(widget.isSaving ? 'Saving PIN…' : 'Save Admin PIN'),
            ),
          ],
        ),
      ),
    );
  }
}
