// SPDX-FileCopyrightText: Copyright 2026 suyu Emulator Project
// SPDX-License-Identifier: GPL-3.0-or-later

/* This file is part of the dynarmic project.
 * Copyright (c) 2018 MerryMage
 * SPDX-License-Identifier: 0BSD
 */

#include "dynarmic/frontend/A64/translate/impl/impl.h"

namespace Dynarmic::A64 {
namespace {

// Packed dot-product expansion.
//
// Each output element is the sum of four byte products. The previous
// translation expanded this one byte at a time (per output: four
// VectorGetElement8 + extend + Mul + Add sequences), which on the ARM64
// backend becomes dozens of scalar lane moves. Instead, process one 64-bit
// chunk (two outputs) with baseline ARMv8.0 ASIMD operations that every
// backend already emits for other translations:
//
//   1. Extend the chunk's bytes to 16 bits (SXTL/UXTL on ARM64). EXT by
//      four bytes first brings the chunk's high four bytes down for the
//      second output.
//   2. Multiply as 16-bit lanes. An s8*s8 product always fits in s16, and
//      a u8*u8 product always fits in u16, so no information is lost here.
//   3. Widen the 16-bit products back to 32 bits -- signing for SDOT (the
//      product is a true s16) and zeroing for UDOT (the product is a true
//      u16). Step 1's extension type and step 3's must match the operand
//      signedness for exactly this reason.
//   4. Two paired adds (ADDP) reduce the four products per output.
//
// Widening operations only consume the low 64 bits of their input, so the
// garbage lanes produced by the EXT in step 1 never reach an output.
// Both operands and the accumulator are read before anything is written,
// so Vd aliasing Vn/Vm remains safe. No host dot-product instruction is
// assumed: this is the same vector widening sequence a compiler would
// emit on an ARMv8.0 host without FEAT_DotProd.
bool DotProduct(TranslatorVisitor& v, bool Q, Imm<2> size, Vec Vm, Vec Vn, Vec Vd, bool is_signed) {
    if (size != 0b10) {
        return v.ReservedValue();
    }

    const size_t datasize = Q ? 128 : 64;
    const size_t chunks = datasize / 64;

    const auto extend8 = [&v, is_signed](const IR::U128& a) {
        return is_signed ? v.ir.VectorSignExtend(8, a) : v.ir.VectorZeroExtend(8, a);
    };
    const auto widen16 = [&v, is_signed](const IR::U128& a) {
        return is_signed ? v.ir.VectorSignExtend(16, a) : v.ir.VectorZeroExtend(16, a);
    };

    IR::U128 result = v.V(datasize, Vd);

    for (size_t part = 0; part < chunks; part++) {
        const IR::U128 chunk_n = v.Vpart(64, Vn, part);
        const IR::U128 chunk_m = v.Vpart(64, Vm, part);

        // Bring this chunk's second group of four bytes (second output) down
        // to the bottom, where the widening extension picks them up. EXT
        // positions are in bits and must be a multiple of 8 on all backends.
        const IR::U128 hi_n = v.ir.VectorExtract(chunk_n, chunk_n, 32);
        const IR::U128 hi_m = v.ir.VectorExtract(chunk_m, chunk_m, 32);

        const IR::U128 prod_lo = v.ir.VectorMultiply(16, extend8(chunk_n), extend8(chunk_m));
        const IR::U128 prod_hi = v.ir.VectorMultiply(16, extend8(hi_n), extend8(hi_m));

        // p0..p3 and p4..p7 as 32-bit lanes, then ADDP across the two
        // operands: [p0+p1, p2+p3, p4+p5, p6+p7].
        const IR::U128 paired_lo = widen16(prod_lo);
        const IR::U128 paired_hi = widen16(prod_hi);
        const IR::U128 sums = v.ir.VectorPairedAdd(32, paired_lo, paired_hi);

        // The second output's partial sums are now in the top half; bring
        // them down and use the 64-bit ADDP form, whose two results are
        // [sums0+sums1, hi0+hi1] = [output0, output1] in the low 64 bits.
        const IR::U128 sums_hi = v.ir.VectorExtract(sums, sums, 64);
        const IR::U128 chunk_result = v.ir.VectorPairedAddLower(32, sums, sums_hi);

        // Accumulate this chunk's two outputs into the result. The 64-bit
        // add's low lane is the only lane read back, so the undefined top
        // lane of chunk_result cannot leak into the output.
        const IR::U128 acc_chunk = part == 0 ? result : v.ir.VectorExtract(result, result, 64);
        const IR::U128 summed = v.ir.VectorAdd(64, acc_chunk, chunk_result);
        result = v.ir.VectorSetElement(64, result, part, v.ir.VectorGetElement(64, summed, 0));
    }

    v.V(datasize, Vd, result);
    return true;
}

}  // Anonymous namespace

bool TranslatorVisitor::SDOT_vec(bool Q, Imm<2> size, Vec Vm, Vec Vn, Vec Vd) {
    return DotProduct(*this, Q, size, Vm, Vn, Vd, true);
}

bool TranslatorVisitor::UDOT_vec(bool Q, Imm<2> size, Vec Vm, Vec Vn, Vec Vd) {
    return DotProduct(*this, Q, size, Vm, Vn, Vd, false);
}

bool TranslatorVisitor::FCMLA_vec(bool Q, Imm<2> size, Vec Vm, Imm<2> rot, Vec Vn, Vec Vd) {
    if (size == 0) {
        return ReservedValue();
    }

    if (!Q && size == 0b11) {
        return ReservedValue();
    }

    const size_t esize = 8U << size.ZeroExtend();

    // TODO: Currently we don't support half-precision floating point
    ASSERT(esize != 16);

    const size_t datasize = Q ? 128 : 64;
    const size_t num_elements = datasize / esize;
    const size_t num_iterations = num_elements / 2;

    const IR::U128 operand1 = V(datasize, Vn);
    const IR::U128 operand2 = V(datasize, Vm);
    const IR::U128 operand3 = V(datasize, Vd);
    IR::U128 result = ir.ZeroVector();

    IR::U32U64 element1;
    IR::U32U64 element2;
    IR::U32U64 element3;
    IR::U32U64 element4;
    for (size_t e = 0; e < num_iterations; ++e) {
        const size_t first = e * 2;
        const size_t second = first + 1;

        switch (rot.ZeroExtend()) {
        case 0b00:  // 0 degrees
            element1 = ir.VectorGetElement(esize, operand2, first);
            element2 = ir.VectorGetElement(esize, operand1, first);
            element3 = ir.VectorGetElement(esize, operand2, second);
            element4 = ir.VectorGetElement(esize, operand1, first);
            break;
        case 0b01:  // 90 degrees
            element1 = ir.FPNeg(ir.VectorGetElement(esize, operand2, second));
            element2 = ir.VectorGetElement(esize, operand1, second);
            element3 = ir.VectorGetElement(esize, operand2, first);
            element4 = ir.VectorGetElement(esize, operand1, second);
            break;
        case 0b10:  // 180 degrees
            element1 = ir.FPNeg(ir.VectorGetElement(esize, operand2, first));
            element2 = ir.VectorGetElement(esize, operand1, first);
            element3 = ir.FPNeg(ir.VectorGetElement(esize, operand2, second));
            element4 = ir.VectorGetElement(esize, operand1, first);
            break;
        case 0b11:  // 270 degrees
            element1 = ir.VectorGetElement(esize, operand2, second);
            element2 = ir.VectorGetElement(esize, operand1, second);
            element3 = ir.FPNeg(ir.VectorGetElement(esize, operand2, first));
            element4 = ir.VectorGetElement(esize, operand1, second);
            break;
        }

        const IR::U32U64 operand3_elem1 = ir.VectorGetElement(esize, operand3, first);
        const IR::U32U64 operand3_elem2 = ir.VectorGetElement(esize, operand3, second);

        result = ir.VectorSetElement(esize, result, first, ir.FPMulAdd(operand3_elem1, element2, element1));
        result = ir.VectorSetElement(esize, result, second, ir.FPMulAdd(operand3_elem2, element4, element3));
    }

    ir.SetQ(Vd, result);
    return true;
}

bool TranslatorVisitor::FCADD_vec(bool Q, Imm<2> size, Vec Vm, Imm<1> rot, Vec Vn, Vec Vd) {
    if (size == 0) {
        return ReservedValue();
    }

    if (!Q && size == 0b11) {
        return ReservedValue();
    }

    const size_t esize = 8U << size.ZeroExtend();

    // TODO: Currently we don't support half-precision floating point
    ASSERT(esize != 16);

    const size_t datasize = Q ? 128 : 64;
    const size_t num_elements = datasize / esize;
    const size_t num_iterations = num_elements / 2;

    const IR::U128 operand1 = V(datasize, Vn);
    const IR::U128 operand2 = V(datasize, Vm);
    IR::U128 result = ir.ZeroVector();

    IR::U32U64 element1;
    IR::U32U64 element3;
    for (size_t e = 0; e < num_iterations; ++e) {
        const size_t first = e * 2;
        const size_t second = first + 1;

        if (rot == 0) {
            element1 = ir.FPNeg(ir.VectorGetElement(esize, operand2, second));
            element3 = ir.VectorGetElement(esize, operand2, first);
        } else if (rot == 1) {
            element1 = ir.VectorGetElement(esize, operand2, second);
            element3 = ir.FPNeg(ir.VectorGetElement(esize, operand2, first));
        }

        const IR::U32U64 operand1_elem1 = ir.VectorGetElement(esize, operand1, first);
        const IR::U32U64 operand1_elem3 = ir.VectorGetElement(esize, operand1, second);

        result = ir.VectorSetElement(esize, result, first, ir.FPAdd(operand1_elem1, element1));
        result = ir.VectorSetElement(esize, result, second, ir.FPAdd(operand1_elem3, element3));
    }

    ir.SetQ(Vd, result);
    return true;
}

}  // namespace Dynarmic::A64
