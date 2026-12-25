"""Compute a quarter swing by velocity Verlet, then mirror it for a full cycle."""
def handle(data):
    import math
    length = max(0.2, min(1.6, float(data["cm"]) / 100))
    theta, omega = math.radians(42), 0.0
    dt = 0.002
    trace = [theta]
    g = 9.81 / length
    while theta > 0:
        omega -= g * math.sin(theta) * dt / 2
        theta += omega * dt
        omega -= g * math.sin(theta) * dt / 2
        trace.append(theta)
    end = len(trace) - 2 + trace[-2] / (trace[-2] - trace[-1])
    angles = [round(trace[round(end * i / 60)], 5) for i in range(60)]
    half = angles + [0] + [-a for a in reversed(angles[1:])]
    return {"seconds": round(4 * dt * end, 4), "angles": half + [-a for a in half]}