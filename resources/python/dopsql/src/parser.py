# Fichier corrigé pour pglast 5.0+
from src.util import get_table_attribute
from pglast import ast
from pglast import visitors
from pglast import enums
from collections import deque
from pglast.visitors import Ancestor


class ImplicitJoin(visitors.Visitor):
    def __init__(self):
        self.right = []
        self.left = []
        self.qual = []

    def iterate(self, node):
        """
        we modify one thing different from default BFS:
        the select statement will be the last node to be visited
        everything else is the same as BFS, also the same as the default official implementation
        """
        select = None
        pending_updates = []
        todo = deque()
        if isinstance(node, (tuple, ast.Node)):
            todo.append((Ancestor(), node))
        else:
            raise ValueError('Bad argument, expected a ast.Node instance or a tuple')

        while todo:
            ancestors, node = todo.popleft()
            is_sequence = isinstance(node, tuple)
            if is_sequence:
                nodes = list(node)
            else:
                nodes = [node]
            index = 0
            while nodes:
                sub_node = nodes.pop(0)
                if is_sequence:
                    sub_ancestors = ancestors / (node, index)
                else:
                    sub_ancestors = ancestors
                if isinstance(sub_node, ast.Node):
                    if isinstance(sub_node, ast.SelectStmt):
                        if sub_node.groupClause is not None:
                            return StopIteration
                        action = visitors.Continue
                        select = sub_node
                    else:
                        action = yield sub_ancestors, sub_node

                    if action is visitors.Continue:
                        for member in sub_node:
                            value = getattr(sub_node, member)
                            if isinstance(value, (tuple, ast.Node)):
                                todo.append((sub_ancestors / (sub_node, member), value))
                    elif action is visitors.Skip:
                        pass
                    else:
                        pending_updates.append(sub_ancestors.update(action))

                elif isinstance(sub_node, tuple):
                    for sub_index, value in enumerate(sub_node):
                        if isinstance(value, (tuple, ast.Node)):
                            todo.append((sub_ancestors / (sub_node, sub_index), value))
                index += 1

        for pending_update in pending_updates:
            pending_update.apply()
            if pending_update.member is None:
                self.root = pending_update.node

        yield Ancestor, select

    visit = None

    def visit_JoinExpr(self, ancestors, node):
        idx = 0
        if isinstance(node.larg, ast.RangeVar):
            self.left.append(node.larg)
        elif isinstance(node.larg, ast.JoinExpr):
            sub_ancestors = ancestors / (node.larg, idx)
            self.visit_JoinExpr(sub_ancestors, node.larg)
        idx += 1
        if isinstance(node.rarg, ast.RangeVar):
            self.right.append(node.rarg)
        elif isinstance(node.rarg, ast.JoinExpr):
            sub_ancestors = ancestors / (node.rarg, idx)
            self.visit_JoinExpr(sub_ancestors, node.rarg)
        idx += 1
        self.qual.append(node.quals)

        if node.jointype == enums.JoinType.JOIN_INNER:
            return visitors.Delete
        else:
            raise Exception

    def visit_SelectStmt(self, ancestors, node):
        if node.fromClause is None:
            node.fromClause = ()
        for item in self.left:
            node.fromClause += (item,)
        for item in self.right:
            node.fromClause += (item,)

        if node.whereClause is None:
            if len(self.qual) == 1:
                node.whereClause = self.qual[0]
            elif len(self.qual) > 1:
                node.whereClause = ast.BoolExpr(boolop=enums.BoolExprType.AND_EXPR, args=())
                for item in self.qual:
                    node.whereClause.args += (item,)
        else:
            temp = node.whereClause
            node.whereClause = ast.BoolExpr(boolop=enums.BoolExprType.AND_EXPR, args=(temp,))
            for item in self.qual:
                node.whereClause.args += (item,)


class aggregationVisit(visitors.Visitor):
    def __init__(self):
        self.root = None
        self.index = None

    def visit_ResTarget(self, ancestors, node):
        if ancestors[1] is self.root:
            if isinstance(node.val, ast.FuncCall):
                if node.val.funcname[0].sval == 'sum' or node.val.funcname[0].sval == 'count' or node.val.funcname[0].sval == 'max':
                    return visitors.Delete

    def visit_SelectStmt(self, ancestors, node):
        self.root = node
        for item in node.targetList:
            if isinstance(item.val, ast.FuncCall):
                if len(item.val.funcname) == 1:
                    if item.val.funcname[0].sval == 'count':
                        node.targetList += (ast.ResTarget(val=ast.A_Const(val=ast.Integer(ival=1))),)
                    elif item.val.funcname[0].sval == 'sum':
                        temp = item.val.args[0]
                        node.targetList += (ast.ResTarget(val=temp),)
                    elif item.val.funcname[0].sval == 'max':
                        temp = item.val.args[0]
                        if hasattr(item.val.args[1].val, 'ival'):
                            self.index = item.val.args[1].val.ival
                        elif hasattr(item.val.args[1].val, 'val'):
                            self.index = item.val.args[1].val.val
                        node.targetList += (ast.ResTarget(val=temp),)


def get_primary_keys(pks, relations):
    relation = [r.strip() for r in relations.split(",")]
    res = []
    for pk in pks:
        if pk[0] in relation:
            left = pk[2].find("(")
            right = pk[2].find(")")
            key = pk[2][left + 1:right]
            res.append(pk[0] + "." + key)
    return res


class userAdder(visitors.Visitor):
    def __init__(self, keys):
        self.keys = keys

    def visit_SelectStmt(self, ancestors, node):
        idx = 0
        renaming = get_rename()
        renaming(node)
        renaming = renaming.rename_dict

        for r in self.keys:
            table_attribute = r.split(".")
            for name in renaming[table_attribute[0]]:
                rename = 'id' + str(idx)
                table = ast.String(sval=rename)
                attri = ast.ColumnRef(fields=(ast.String(sval=name), ast.String(sval=table_attribute[1])))
                node.targetList += (ast.ResTarget(val=ast.FuncCall(funcname=(ast.String(sval='concat'),),
                                                                    args=(table, attri)), name=rename),)
                idx += 1


class check_expr(visitors.Visitor):
    def __init__(self, predicate):
        self.pred = predicate
        self.found = False
        self.test = False

    def visit_A_Expr(self, ancestors, node):
        self.found = self.found or (node == self.pred)


class complete_query(visitors.Visitor):
    def __init__(self, fks):
        self.fk_dic = {}
        for fk in fks:
            src_table = fk[0]
            split = fk[2].split("REFERENCES ")
            left1 = split[0].find("(")
            right1 = split[0].find(")")
            src_key = split[0][left1 + 1:right1]
            left2 = split[1].find("(")
            right2 = split[1].find(")")
            dest_key = split[1][left2 + 1:right2]
            dest_table = split[1][0:left2]
            self.fk_dic[(src_table, src_key)] = (dest_table, dest_key)

    def check_condition(self, node, src_rename, dest_rename, src_key, dest_key):
        Break = False
        for dest in dest_rename:
            c1 = ast.A_Expr(kind=enums.A_Expr_Kind.AEXPR_OP, name=(ast.String(sval="="),),
                            lexpr=ast.ColumnRef(
                                fields=(ast.String(sval=src_rename), ast.String(sval=src_key[0].strip()))),
                            rexpr=ast.ColumnRef(
                                fields=(ast.String(sval=dest), ast.String(sval=dest_key[0].strip()))))
            c2 = ast.A_Expr(kind=enums.A_Expr_Kind.AEXPR_OP, name=(ast.String(sval="="),),
                            lexpr=ast.ColumnRef(
                                fields=(ast.String(sval=dest), ast.String(sval=dest_key[0].strip()),)),
                            rexpr=ast.ColumnRef(
                                fields=(ast.String(sval=src_rename), ast.String(sval=src_key[0].strip()),)))
            c3 = ast.A_Expr(kind=enums.A_Expr_Kind.AEXPR_OP, name=(ast.String(sval="="),),
                            lexpr=ast.ColumnRef(
                                fields=(ast.String(sval=src_key[0].strip()),)),
                            rexpr=ast.ColumnRef(
                                fields=(ast.String(sval=dest_key[0].strip()),)))
            c4 = ast.A_Expr(kind=enums.A_Expr_Kind.AEXPR_OP, name=(ast.String(sval="="),),
                            lexpr=ast.ColumnRef(
                                fields=(ast.String(sval=dest_key[0].strip()),)),
                            rexpr=ast.ColumnRef(
                                fields=(ast.String(sval=src_key[0].strip()),)))
            r1 = check_expr(c1)
            r1(node.whereClause)
            r2 = check_expr(c2)
            r2(node.whereClause)
            r3 = check_expr(c3)
            r3(node.whereClause)
            r4 = check_expr(c4)
            r4(node.whereClause)
            result = r1.found or r2.found or r3.found or r4.found
            if result:
                Break = True
                break
        return Break

    def visit_SelectStmt(self, ancestors, node):
        renaming = get_rename()
        renaming(node)
        relation_dict = renaming.rename_dict
        flag = True
        while flag:
            visited = False
            for fk in self.fk_dic.keys():
                if fk[0] in relation_dict.keys() and self.fk_dic[fk][0] not in relation_dict.keys():
                    rename = self.fk_dic[fk][0] + str(0)
                    item = ast.RangeVar(relname=self.fk_dic[fk][0], inh=True, alias=ast.Alias(aliasname=rename))
                    node.fromClause += (item,)
                    relation_dict[self.fk_dic[fk][0]] = [rename]
                    conditions = ()
                    src_key = fk[1].split(",")
                    dest_key = self.fk_dic[fk][1].split(",")
                    for i in range(len(src_key)):
                        c = ast.A_Expr(kind=enums.A_Expr_Kind.AEXPR_OP, name=(ast.String(sval="="),),
                                       lexpr=ast.ColumnRef(fields=(ast.String(sval=relation_dict[fk[0]][0]),
                                                                    ast.String(sval=src_key[i].strip()))),
                                       rexpr=ast.ColumnRef(
                                           fields=(ast.String(sval=rename), ast.String(sval=dest_key[i].strip()))))
                        conditions += (c,)
                    if node.whereClause is None:
                        if len(conditions) == 1:
                            node.whereClause = conditions[0]
                        elif len(conditions) > 1:
                            node.whereClause = ast.BoolExpr(boolop=enums.BoolExprType.AND_EXPR, args=())
                            for condition in conditions:
                                node.whereClause.args += (condition,)
                    else:
                        temp = node.whereClause
                        node.whereClause = ast.BoolExpr(boolop=enums.BoolExprType.AND_EXPR, args=(temp,))
                        for condition in conditions:
                            node.whereClause.args += (condition,)
                    visited = True

                if fk[0] in relation_dict.keys() and self.fk_dic[fk][0] in relation_dict.keys():
                    src_rename = relation_dict[fk[0]]
                    dest_rename = relation_dict[self.fk_dic[fk][0]]
                    src_key = fk[1].split(",")
                    dest_key = self.fk_dic[fk][1].split(",")
                    for src in src_rename:
                        if not (self.check_condition(node, src, dest_rename, src_key, dest_key)):
                            rename = self.fk_dic[fk][0] + str(len(relation_dict[self.fk_dic[fk][0]]))
                            relation_dict[self.fk_dic[fk][0]].append(rename)
                            item = ast.RangeVar(relname=self.fk_dic[fk][0], inh=True, alias=ast.Alias(aliasname=rename))
                            node.fromClause += (item,)
                            conditions = ()
                            for i in range(len(src_key)):
                                c = ast.A_Expr(kind=enums.A_Expr_Kind.AEXPR_OP, name=(ast.String(sval="="),),
                                               lexpr=ast.ColumnRef(
                                                   fields=(ast.String(sval=src),
                                                           ast.String(sval=src_key[i].strip()))),
                                               rexpr=ast.ColumnRef(
                                                   fields=(ast.String(sval=rename),
                                                           ast.String(sval=dest_key[i].strip()))))
                                conditions += (c,)
                            if node.whereClause is None:
                                if len(conditions) == 1:
                                    node.whereClause = conditions[0]
                                elif len(conditions) > 1:
                                    node.whereClause = ast.BoolExpr(boolop=enums.BoolExprType.AND_EXPR, args=())
                                    for condition in conditions:
                                        node.whereClause.args += (condition,)
                            else:
                                temp = node.whereClause
                                node.whereClause = ast.BoolExpr(boolop=enums.BoolExprType.AND_EXPR, args=(temp,))
                                for condition in conditions:
                                    node.whereClause.args += (condition,)
            flag = visited




class add_table_name(visitors.Visitor):
    '''
    add the table either renaming or not to the column
    '''

    def __init__(self, select_node, schema):
        # Accepter les 2 arguments comme avant
        self.schema = schema
        self.rename_dict = {}

        # Initialiser le renaming dès la création
        renaming = get_rename()
        renaming(select_node)
        self.rename_dict = renaming.rename_dict

    def visit_ColumnRef(self, ancestors, node):
        fields = node.fields

        # Vérifier qu'il y a des fields
        if not fields or len(fields) == 0:
            return

        first_field = fields[0]

        # Gérer SELECT * (A_Star object)
        if isinstance(first_field, ast.A_Star):
            return

        # Gérer les colonnes normales (String object)
        if hasattr(first_field, 'sval'):
            attribute = first_field.sval  # pglast 5.0+
        elif hasattr(first_field, 'val'):
            attribute = first_field.val  # pglast ancien
        else:
            return

        # Chercher la table correspondante
        for table in self.rename_dict.keys():
            table_attr = self.schema[table]
            if attribute in table_attr:
                # self.rename_dict[table] length should be 1, otherwise this
                # is an ambiguous column
                node.fields = (ast.String(sval=self.rename_dict[table][0]),) + node.fields
                break


class get_rename(visitors.Visitor):
    def __init__(self):
        self.rename_dict = {}

    def visit_SelectStmt(self, ancestors, node):
        for item in node.fromClause:
            if isinstance(item, ast.RangeVar):
                if item.relname not in self.rename_dict.keys():
                    if item.alias is None:
                        self.rename_dict[item.relname] = [item.relname]
                    else:
                        self.rename_dict[item.relname] = [item.alias.aliasname]
                else:
                    if item.alias is None:
                        self.rename_dict[item.relname].append(item.relname)
                    else:
                        self.rename_dict[item.relname].append(item.alias.aliasname)


class group_by(visitors.Visitor):
    def __init__(self):
        self.root = None
        self.group = None

    def visit_ResTarget(self, ancestors, node):
        if node.val in self.group:
            return visitors.Delete

    def visit_SelectStmt(self, ancestors, node):
        self.root = node
        self.group = node.groupClause
        new_selection = ast.FuncCall(funcname=(ast.String(sval='concat'),), args=self.group)
        node.targetList = (ast.ResTarget(val=new_selection),) + node.targetList
        node.groupClause = None


class get_subquery(visitors.Visitor):
    def __init__(self):
        self.node = None

    def visit_SelectStmt(self, ancestors, node):
        if isinstance(node.fromClause[0], ast.RangeSubselect):
            self.node = node.fromClause[0].subquery


class check_type(visitors.Visitor):
    def __init__(self, relations):
        self.subquery = False
        self.groupby = False
        self.selfjoin = False
        self.max = None
        self.l = 0
        self._relation = relations

    def visit_SelectStmt(self, ancestors, node):
        if isinstance(node.fromClause[0], ast.RangeSubselect):
            self.subquery = True
            for item in node.targetList:
                if isinstance(item.val, ast.FuncCall):
                    if len(item.val.funcname) == 1:
                        if item.val.funcname[0].sval == 'max':
                            self.max = True
        else:
            if self.subquery:
                ImplicitJoin()(node)

            for item in node.targetList:
                if isinstance(item.val, ast.FuncCall):
                    if len(item.val.funcname) == 1:
                        if item.val.funcname[0].sval == 'max':
                            self.max = True

            renaming = get_rename()
            renaming(node)
            relation_dict = renaming.rename_dict
            for k in relation_dict.keys():
                if k in self._relation:
                    self.l += len(relation_dict[k])
                if len(relation_dict[k]) >= 2:
                    self.selfjoin = True

            if node.groupClause is not None:
                self.groupby = True


if __name__ == '__main__':
    pass
