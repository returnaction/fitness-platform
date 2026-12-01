import 'package:flutter/material.dart';
import 'package:flutter/services.dart';

/// The endpoints are the first and last permitted multiples of [step].
class QuantityField extends StatelessWidget {
  const QuantityField({
    super.key,
    required this.controller,
    required this.label,
    required this.quantity,
    required this.first,
    required this.last,
    required this.step,
    required this.onChanged,
    this.error,
    this.hint,
    this.labelAbove = false,
  });
  final TextEditingController controller;
  final String label, quantity;
  final int first, last, step;
  final String? error, hint;
  final bool labelAbove;
  final ValueChanged<String> onChanged;

  int? adjacent(int? current, {required bool increase}) {
    if (current == null || current < first) return increase ? first : null;
    if (current > last) return increase ? null : last;
    final remainder = current % step;
    if (increase) {
      if (current == last) return null;
      return current + (step - remainder);
    }
    if (current == first) return null;
    return current - (remainder == 0 ? step : remainder);
  }

  Widget adjust(bool increase, int? next) => IconButton(
    tooltip: '${increase ? 'Increase' : 'Decrease'} $quantity',
    icon: Icon(increase ? Icons.add : Icons.remove),
    onPressed: next == null
        ? null
        : () {
            final text = next.toString();
            controller.value = TextEditingValue(
              text: text,
              selection: TextSelection.collapsed(offset: text.length),
            );
            onChanged(text);
          },
  );

  @override
  Widget build(BuildContext context) {
    final current = int.tryParse(controller.text);
    final input = TextField(
      controller: controller,
      textAlign: TextAlign.center,
      keyboardType: TextInputType.number,
      inputFormatters: [FilteringTextInputFormatter.digitsOnly],
      decoration: InputDecoration(
        labelText: labelAbove ? null : label,
        contentPadding: labelAbove
            ? const EdgeInsets.symmetric(vertical: 12)
            : null,
        helperText: hint,
        errorText: error,
      ),
      onChanged: onChanged,
    );
    final controls = Row(
      children: [
        adjust(false, adjacent(current, increase: false)),
        Expanded(
          child: labelAbove ? Semantics(label: label, child: input) : input,
        ),
        adjust(true, adjacent(current, increase: true)),
      ],
    );
    if (!labelAbove) return controls;
    return Column(
      crossAxisAlignment: CrossAxisAlignment.stretch,
      children: [
        ExcludeSemantics(
          child: Text(label, style: Theme.of(context).textTheme.labelLarge),
        ),
        controls,
      ],
    );
  }
}
