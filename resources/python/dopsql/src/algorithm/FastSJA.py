# -*- coding: utf-8 -*-
import math
import sys
import random
import cplex
import numpy as np
import gc
import multiprocessing
from multiprocessing.sharedctypes import Value
from ctypes import c_double

# Variables globales pour le processus principal
entities = []
connections = []
downward_sensitivity = 0
aggregation_values = []
real_query_result = 0
input_result = []
global_sensitivity = 0
epsilon = 1
beta = 0.1
processor_num = 1
approximate_factor = 0
noised_result = 0
primals = None
duals = None
stop_primals = None
stop_duals = None
early_stops = None
global_max = None


class Optimizer(cplex.callbacks.SimplexCallback):
    def __call__(self):
        value = self.get_objective_value()
        if self.LP_type == 0:
            self.primals[self.tau_index] = value
            if self.global_max.value <= self.factor + value:
                self.global_max.value = self.factor + value

            if self.stop_duals[self.tau_index] == 1 or abs(self.duals[self.tau_index] - value) <= self.tau or self.early_stops[self.tau_index] == 1:
                self.abort()
        else:
            self.duals[self.tau_index] = value
            if value + self.factor < self.global_max.value:
                self.early_stops[self.tau_index] = 1
                self.abort()
            if self.stop_primals[self.tau_index] == 1 or abs(self.primals[self.tau_index] - value) <= self.tau:
                self.abort()


def ReadInput():
    global entities
    global connections
    global downward_sensitivity
    global aggregation_values
    global real_query_result
    global input_result

    entities_sensitivity_dic = {}
    id_dic = {}
    id_num = 0
    downward_sensitivity = 0

    entities = []
    connections = []
    aggregation_values = []

    reorder_ids = {}
    num_id = 0

    for line in input_result:
        ids = line[1:]
        for id in ids:
            temp_id = id
            if temp_id not in reorder_ids:
                reorder_ids[temp_id] = num_id
                num_id += 1

    for line in input_result:
        elements = list(line)
        connection = []
        aggregation_value = float(elements[0])

        for element in elements[1:]:
            element = reorder_ids[element]
            if element in id_dic.keys():
                element = id_dic[element]
            else:
                entities.append(id_num)
                id_dic[element] = id_num
                element = id_num
                id_num += 1

            if element in entities_sensitivity_dic.keys():
                entities_sensitivity_dic[element] += aggregation_value
            else:
                entities_sensitivity_dic[element] = aggregation_value

            if downward_sensitivity <= entities_sensitivity_dic[element]:
                downward_sensitivity = entities_sensitivity_dic[element]

            connection.append(element)
        connections.append(connection)
        aggregation_values.append(aggregation_value)

    real_query_result = sum(aggregation_values)


def LapNoise():
    a = random.uniform(0, 1)
    b = math.log(1 / (1 - a))
    c = random.uniform(0, 1)
    if c > 0.5:
        return b
    else:
        return -b


def RunAlgorithm():
    global global_sensitivity
    global connections
    global downward_sensitivity
    global epsilon
    global beta
    global real_query_result
    global approximate_factor
    global processor_num
    global entities
    global aggregation_values

    global primals
    global duals
    global stop_primals
    global stop_duals
    global early_stops
    global global_max

    base = 5.5
    max_i = int(math.log(global_sensitivity, base))
    if max_i <= 1:
        max_i += 1

    Q_tau = {}
    tilde_Q_tau = {}
    hat_Q_tau = {}

    primals = multiprocessing.Manager().dict()
    duals = multiprocessing.Manager().dict()
    stop_primals = multiprocessing.Manager().dict()
    stop_duals = multiprocessing.Manager().dict()
    early_stops = multiprocessing.Manager().dict()
    global_max = Value(c_double, -global_sensitivity / epsilon, lock=True)

    arrangement_of_tau_ids = []
    for i in range(processor_num):
        arrangement_of_tau_ids.append([])

    j = 0
    for ii in range(max_i):
        i = max_i - ii
        tau = math.pow(base, i)
        arrangement_of_tau_ids[j].append(i)
        j = (j + 1) % processor_num

        Q_tau[i] = 0
        hat_Q_tau[i] = LapNoise() * tau / epsilon * max_i * (approximate_factor + 1)
        tilde_Q_tau[i] = hat_Q_tau[i] - tau / epsilon * max_i * math.log(max_i / beta) * (approximate_factor + 1)

        primals[i] = 0
        duals[i] = 10 * real_query_result
        stop_duals[i] = 0
        stop_primals[i] = 0
        early_stops[i] = 0

    threads = []
    for i in range(processor_num):
        threads.append(multiprocessing.Process(target=ThresholdRunAlgorithm, args=(
            base, downward_sensitivity, arrangement_of_tau_ids[i], 1, tilde_Q_tau,
            entities, connections, aggregation_values, approximate_factor,
            primals, duals, stop_primals, stop_duals, early_stops, global_max)))
        threads[i].start()

    for i in range(processor_num):
        threads[i].join()

    max_ind = 1
    max_val = 0

    for i in range(1, max_i + 1):
        tau = math.pow(base, i)
        if tau >= downward_sensitivity:
            Q_tau[i] = real_query_result
        else:
            if stop_duals[i] == 1:
                Q_tau[i] = duals[i]
            else:
                Q_tau[i] = primals[i]

        hat_Q_tau[i] += Q_tau[i]
        tilde_Q_tau[i] += Q_tau[i]

        if early_stops[i] == 1:
            continue

        if tilde_Q_tau[i] > max_val:
            max_val = tilde_Q_tau[i]
            max_ind = i

    final_res = tilde_Q_tau[max_ind]
    return final_res


def ThresholdRunAlgorithm(base, ds, assigned_ids, lp_type, tilde_q,
                          ent, conn, agg_vals, approx_factor,
                          prims, dls, stop_prims, stop_dls, early, gmax):
    for i in assigned_ids:
        tau = math.pow(base, i)
        if tau < ds:
            LPSolver(tau, lp_type, i, tilde_q[i],
                    ent, conn, agg_vals, approx_factor,
                    prims, dls, stop_prims, stop_dls, early, gmax)


def LPSolver(tau, lp_type, tau_idx, factor,
            ent, conn, agg_vals, approx_factor,
            prims, dls, stop_prims, stop_dls, early, gmax):

    num_constraints = len(ent)
    num_variables = len(conn)

    cpx = cplex.Cplex()
    cpx.objective.set_sense(cpx.objective.sense.maximize)

    obj = np.ones(num_variables)
    ub = np.zeros(num_variables)

    for i in range(num_variables):
        ub[i] = agg_vals[i]

    cpx.variables.add(obj=obj, ub=ub)

    rhs = np.ones(num_constraints) * tau
    senses = "L" * num_constraints
    cpx.linear_constraints.add(rhs=rhs, senses=senses)

    cols = []
    rows = []
    vals = []

    for i in range(num_variables):
        for j in conn[i]:
            cols.append(i)
            rows.append(j)
            vals.append(1)

    cpx.linear_constraints.set_coefficients(zip(rows, cols, vals))

    cpx.set_log_stream(None)
    cpx.set_error_stream(None)
    cpx.set_warning_stream(None)
    cpx.set_results_stream(None)

    if lp_type == 0:
        cpx.parameters.lpmethod.set(1)
    else:
        cpx.parameters.lpmethod.set(2)

    optimizer = cpx.register_callback(Optimizer)
    optimizer.threshold = tau * approx_factor
    optimizer.tau = tau
    optimizer.LP_type = lp_type
    optimizer.tau_index = tau_idx
    optimizer.factor = factor
    optimizer.primals = prims
    optimizer.duals = dls
    optimizer.stop_primals = stop_prims
    optimizer.stop_duals = stop_dls
    optimizer.early_stops = early
    optimizer.global_max = gmax

    cpx.solve()

    if lp_type == 0 and cpx.solution.get_status() == cpx.solution.status.optimal:
        prims[tau_idx] = cpx.solution.get_objective_value()
        if gmax.value <= factor + prims[tau_idx]:
            gmax.value = factor + prims[tau_idx]
        stop_prims[tau_idx] = 1
        if gmax.value <= factor + prims[tau_idx]:
            gmax.value = factor + prims[tau_idx]

    elif lp_type == 1 and cpx.solution.get_status() == cpx.solution.status.optimal:
        dls[tau_idx] = cpx.solution.get_objective_value()
        if gmax.value <= factor + dls[tau_idx]:
            gmax.value = factor + dls[tau_idx]
        stop_dls[tau_idx] = 1
        if gmax.value <= factor + dls[tau_idx]:
            gmax.value = factor + dls[tau_idx]


def processFastSJA(result, e=1, b=0.1, gs=1000000, afactor=0, p_num=1):
    gc.enable()

    global input_result
    input_result = result

    global epsilon
    epsilon = e

    global beta
    beta = b

    global global_sensitivity
    global_sensitivity = gs

    global processor_num
    processor_num = p_num

    global approximate_factor
    approximate_factor = afactor

    global real_query_result
    global noised_result

    processor_num = int(processor_num)
    if processor_num < 1:
        processor_num = 1

    ReadInput()
    noised_result = RunAlgorithm()


def get_result():
    global real_query_result
    global noised_result
    return real_query_result, noised_result


if __name__ == "__main__":
    processFastSJA(sys.argv[1:])
